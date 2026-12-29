package com.lumen.exam.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 题图服务：把题卡对应的原卷 PDF 页面渲染成 PNG（连同原卷里的地图/示意图一起展示），
 * 并按原卷实际情况标记题卡展示策略：
 * - PAGE：原卷含图，可展示第 N 题所在页；
 * - SOURCE_TEXT_ONLY：原卷 PDF 为网页整理的纯文本版（不含任何图形），只能提示查看原卷 PDF；
 * - NOT_FOUND：未找到 PDF 或未定位到题号所在页。
 *
 * <p>题号所在的页码按以下顺序确定：
 * 1) 扫描件（无文字层）读取 page-index 目录下的题页索引 JSON；
 * 2) 文字版逐页扫描行首题号（N. / （N） / 英语空号 ____N____）。
 */
@Service
public class PaperPageService {

    /** 渲染分辨率：120 DPI 下 A4 约 990×1400，图文清晰且体积可控 */
    private static final int RENDER_DPI = 120;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PaperFileService paperFileService;
    private final PaperStorage storage;

    /** 题号 → (所在页, 该页是否含图) 的解析结果：内存缓存，按「文件签名#题号」 */
    private final Map<String, PageHint> hintCache = new ConcurrentHashMap<>();
    /** 题号所在页（0 基）：按「文件签名#题号」缓存，供内部定位复用 */
    private final Map<String, Optional<Integer>> questionPageCache = new ConcurrentHashMap<>();
    /** 单页是否含嵌入图片：按「文件签名#页码」缓存 */
    private final Map<String, Boolean> figureCache = new ConcurrentHashMap<>();

    /** 题号解析结果：页码（0 基）+ 该页是否有图 */
    private record PageHint(int pageIndex, boolean hasFigure) {
    }

    /** 渲染/解析版本号：改缓存策略或渲染参数时递增，自动作废旧缓存 */
    private static final String CACHE_VERSION = "v2";
    /** 内存缓存上限：96MB，防止大量原卷页常驻堆导致 OOM */
    private static final long MEMORY_CACHE_MAX_BYTES = 96L * 1024 * 1024;
    /** 磁盘缓存上限：600MB，超出按最久未访问优先清理 */
    private static final long DISK_CACHE_MAX_BYTES = 600L * 1024 * 1024;
    /** 每写若干次缓存做一次容量检查，避免每次请求都遍历目录 */
    private static final long PRUNE_EVERY_WRITES = 50;

    private final ByteLruCache memoryCache = new ByteLruCache(MEMORY_CACHE_MAX_BYTES);
    private final AtomicLong cacheWrites = new AtomicLong();
    /** 题图 PNG 磁盘缓存目录；不可用时为 null，退化为纯内存缓存 */
    private final Path cacheDir;

    /** 供单元测试使用，默认读取项目内的试卷目录 */
    public PaperPageService(PaperFileService paperFileService) {
        this(paperFileService, new PaperStorage(), "");
    }

    /** 供单元测试使用：显式指定存储根目录 */
    public PaperPageService(PaperFileService paperFileService, PaperStorage storage) {
        this(paperFileService, storage, "");
    }

    @Autowired
    public PaperPageService(PaperFileService paperFileService, PaperStorage storage,
                            @Value("${exam.paper-cache-dir:}") String cacheDir) {
        this.paperFileService = paperFileService;
        this.storage = storage;
        this.cacheDir = resolveCacheDir(cacheDir);
    }

    private static Path resolveCacheDir(String configured) {
        try {
            Path dir = configured == null || configured.isBlank()
                    ? Path.of(System.getProperty("java.io.tmpdir"), "exam-paper-cache")
                    : Path.of(configured.trim());
            Files.createDirectories(dir);
            System.out.println("[PaperPage] 题图磁盘缓存目录: " + dir.toAbsolutePath());
            return dir;
        } catch (Exception e) {
            System.out.println("[PaperPage] 题图磁盘缓存目录不可用，改用纯内存缓存: " + e.getMessage());
            return null;
        }
    }

    /** 给单题题卡补充原卷题图信息：可渲染的题图页地址、原卷 PDF 链接与题图状态 */
    public void enrich(QuestionCard card) {
        if (card == null) {
            return;
        }
        String subject = card.getSubject();
        card.setPdfUrl(PaperFileService.WEB_BASE + "/papers/" + card.getYear() + "/" + encode(subject));
        card.setFigureStatus("NOT_FOUND");
        try {
            int year = Integer.parseInt(card.getYear());
            Optional<Path> pdf = paperFileService.findPdf(year, subject);
            if (pdf.isEmpty()) {
                return;
            }
            Optional<PageHint> hint = resolveHint(pdf.get(), card.getNo());
            if (hint.isEmpty()) {
                return;
            }
            if (!hint.get().hasFigure()) {
                // 定位到了页，但该页没有任何图形（网页整理的纯文本版卷子）：只能提示看原卷 PDF
                card.setFigureStatus("SOURCE_TEXT_ONLY");
                return;
            }
            card.setFigureStatus("PAGE");
            card.setImagePageUrl(PaperFileService.WEB_BASE + "/papers/" + year + "/" + encode(subject)
                    + "/question/" + card.getNo() + "/page");
        } catch (Exception e) {
            System.out.println("[PaperPage] 补充题图失败: " + e.getMessage());
        }
    }

    /** 把第 no 题所在的原卷页面渲染为 PNG；原卷无图或定位失败返回空 */
    public Optional<byte[]> renderQuestionPage(int year, String subject, int no) {
        Optional<Path> pdf = paperFileService.findPdf(year, subject);
        if (pdf.isEmpty() || no < 1 || no > 99) {
            return Optional.empty();
        }
        try {
            Optional<PageHint> hint = resolveHint(pdf.get(), no);
            if (hint.isEmpty() || !hint.get().hasFigure()) {
                return Optional.empty();
            }
            String key = cacheKey(pdf.get(), hint.get().pageIndex());

            byte[] inMemory = memoryCache.get(key);
            if (inMemory != null) {
                return Optional.of(inMemory);
            }
            byte[] onDisk = readDiskCache(key);
            if (onDisk != null) {
                memoryCache.put(key, onDisk);
                return Optional.of(onDisk);
            }

            byte[] png = renderPage(pdf.get(), hint.get().pageIndex());
            memoryCache.put(key, png);
            writeDiskCache(key, png);
            return Optional.of(png);
        } catch (Exception e) {
            System.out.println("[PaperPage] 渲染题图失败: " + e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 解析「第 no 题在第几页、该页有没有图」，三级缓存：内存 → 磁盘 meta → 现场解析 PDF。
     * 现场解析要打开 PDF 并扫描文字层，单次可达数秒；结果落盘后重启也能秒回。
     */
    private Optional<PageHint> resolveHint(Path pdf, int no) {
        String key = signature(pdf) + "#" + no;
        PageHint memory = hintCache.get(key);
        if (memory != null) {
            return Optional.of(memory);
        }
        PageHint onDisk = readHintCache(key);
        if (onDisk != null) {
            hintCache.put(key, onDisk);
            questionPageCache.put(key, Optional.of(onDisk.pageIndex()));
            figureCache.put(signature(pdf) + "#" + onDisk.pageIndex(), onDisk.hasFigure());
            return Optional.of(onDisk);
        }
        Optional<Integer> pageIndex = findQuestionPage(pdf, no);
        if (pageIndex.isEmpty()) {
            return Optional.empty();
        }
        PageHint hint = new PageHint(pageIndex.get(), hasFigureOnPage(pdf, pageIndex.get()));
        hintCache.put(key, hint);
        writeHintCache(key, hint);
        return Optional.of(hint);
    }

    /** 真正的 PDF 页渲染（200~300ms CPU），只在内存和磁盘都没命中时执行 */
    private static byte[] renderPage(Path pdf, int pageIndex) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            BufferedImage image = new PDFRenderer(doc)
                    .renderImageWithDPI(pageIndex, RENDER_DPI, ImageType.RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        }
    }

    /**
     * 缓存键：原卷签名 + 页码 + 渲染参数。用 SHA-256 归一成 ASCII 文件名，
     * 原卷被替换（签名的 mtime/大小变化）后旧文件自然失效，不会读到过期图。
     */
    private static String cacheKey(Path pdf, int pageIndex) {
        return sha256Hex(signature(pdf) + "|page=" + pageIndex + "|dpi=" + RENDER_DPI + "|" + CACHE_VERSION);
    }

    /** 解析结果缓存键：签名 + 题号，与渲染参数无关 */
    private static String hintKey(String signatureAndNo) {
        return sha256Hex(signatureAndNo + "|" + CACHE_VERSION);
    }

    private static String sha256Hex(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    /** 题号解析结果落盘：{"page":12,"figure":true}，重启后不用再扫 PDF */
    private PageHint readHintCache(String signatureAndNo) {
        if (cacheDir == null) {
            return null;
        }
        Path file = cacheDir.resolve(hintKey(signatureAndNo) + ".json");
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            JsonNode node = JSON.readTree(file.toFile());
            if (!node.path("page").isInt()) {
                return null;
            }
            return new PageHint(node.path("page").asInt(), node.path("figure").asBoolean(false));
        } catch (Exception e) {
            System.out.println("[PaperPage] 读取题号缓存失败: " + e.getMessage());
            return null;
        }
    }

    private void writeHintCache(String signatureAndNo, PageHint hint) {
        if (cacheDir == null) {
            return;
        }
        Path target = cacheDir.resolve(hintKey(signatureAndNo) + ".json");
        Path temp = cacheDir.resolve(target.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            String json = "{\"page\":" + hint.pageIndex() + ",\"figure\":" + hint.hasFigure() + "}";
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailed) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            System.out.println("[PaperPage] 写题号缓存失败: " + e.getMessage());
            try {
                Files.deleteIfExists(temp);
            } catch (Exception ignored) {
            }
        }
    }

    private byte[] readDiskCache(String key) {
        if (cacheDir == null) {
            return null;
        }
        Path file = cacheDir.resolve(key + ".png");
        try {
            if (!Files.isRegularFile(file) || Files.size(file) <= 0) {
                return null;
            }
            // 读一次就更新时间戳，供容量清理时判断「最近用过」
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
            return Files.readAllBytes(file);
        } catch (Exception e) {
            System.out.println("[PaperPage] 读取题图缓存失败: " + e.getMessage());
            return null;
        }
    }

    private void writeDiskCache(String key, byte[] png) {
        if (cacheDir == null || png == null || png.length == 0) {
            return;
        }
        Path target = cacheDir.resolve(key + ".png");
        Path temp = cacheDir.resolve(key + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.write(temp, png);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailed) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (cacheWrites.incrementAndGet() % PRUNE_EVERY_WRITES == 0) {
                pruneDiskCache();
            }
        } catch (Exception e) {
            System.out.println("[PaperPage] 写题图缓存失败: " + e.getMessage());
            try {
                Files.deleteIfExists(temp);
            } catch (Exception ignored) {
            }
        }
    }

    /** 磁盘缓存超过上限时，按最久未访问顺序删到 90% 以下 */
    private void pruneDiskCache() {
        if (cacheDir == null) {
            return;
        }
        try {
            List<Path> files = new ArrayList<>();
            long total = 0;
            try (var stream = Files.list(cacheDir)) {
                for (Path p : (Iterable<Path>) stream::iterator) {
                    if (!p.getFileName().toString().endsWith(".png")) {
                        continue;
                    }
                    files.add(p);
                    total += Files.size(p);
                }
            }
            if (total <= DISK_CACHE_MAX_BYTES) {
                return;
            }
            files.sort(Comparator.comparingLong(PaperPageService::lastModified));
            long target = (long) (DISK_CACHE_MAX_BYTES * 0.9);
            int removed = 0;
            for (Path p : files) {
                if (total <= target) {
                    break;
                }
                long size = Files.size(p);
                if (Files.deleteIfExists(p)) {
                    total -= size;
                    removed++;
                }
            }
            System.out.println("[PaperPage] 题图缓存清理完成，删除 " + removed + " 个文件，剩余 "
                    + (total / 1024 / 1024) + "MB");
        } catch (Exception e) {
            System.out.println("[PaperPage] 题图缓存清理失败: " + e.getMessage());
        }
    }

    private static long lastModified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (Exception e) {
            return 0L;
        }
    }

    /** 按字节数限量的 LRU：题图页动辄几百 KB，按条数限制不可控，按体积算更稳 */
    private static final class ByteLruCache {
        private final long maxBytes;
        private long currentBytes;
        private final LinkedHashMap<String, byte[]> map = new LinkedHashMap<>(64, 0.75f, true);

        ByteLruCache(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        synchronized byte[] get(String key) {
            return map.get(key);
        }

        synchronized void put(String key, byte[] value) {
            if (value == null) {
                return;
            }
            byte[] previous = map.put(key, value);
            if (previous != null) {
                currentBytes -= previous.length;
            }
            currentBytes += value.length;
            var iterator = map.entrySet().iterator();
            while (currentBytes > maxBytes && iterator.hasNext()) {
                Map.Entry<String, byte[]> eldest = iterator.next();
                currentBytes -= eldest.getValue().length;
                iterator.remove();
            }
        }
    }

    /**
     * 指定页是否含嵌入图片（扫描件整页是一张图、文字卷的示意图也是图）。
     * 只解析这一页，不再遍历整本 PDF —— 整本扫一遍在大扫描件上要十几秒。
     */
    private boolean hasFigureOnPage(Path pdf, int pageIndex) {
        String key = signature(pdf) + "#" + pageIndex;
        return figureCache.computeIfAbsent(key, k -> {
            try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
                if (pageIndex < 0 || pageIndex >= doc.getNumberOfPages()) {
                    return false;
                }
                return pageImageCount(doc.getPage(pageIndex)) > 0;
            } catch (Exception e) {
                System.out.println("[PaperPage] 检查原卷图片失败: " + e.getMessage());
                return false;
            }
        });
    }

    private static int pageImageCount(PDPage page) {
        PDResources res = page.getResources();
        if (res == null) {
            return 0;
        }
        int count = 0;
        try {
            for (var name : res.getXObjectNames()) {
                try {
                    if (res.getXObject(name) instanceof PDImageXObject) {
                        count++;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return count;
    }

    /** 定位题号所在的 PDF 页（0 基）：优先题页索引，其次逐页扫描文字层 */
    private Optional<Integer> findQuestionPage(Path pdf, int no) {
        String key = signature(pdf) + "#" + no;
        return questionPageCache.computeIfAbsent(key, k -> {
            Optional<Integer> indexed = findPageInIndex(pdf, no);
            return indexed.isPresent() ? indexed : findPageInText(pdf, no);
        });
    }

    /**
     * 读取扫描件的题页索引：<exam.paper-root>/page-index/<原卷文件名去后缀>.json，
     * 结构 {"questions": {"题号": 页码(从 1 开始)}}。索引不存在或未收录该题返回空。
     */
    private Optional<Integer> findPageInIndex(Path pdf, int no) {
        String fileName = pdf.getFileName().toString();
        String base = fileName.endsWith(".pdf") ? fileName.substring(0, fileName.length() - 4) : fileName;
        Path indexFile = storage.indexDir().resolve(base + ".json");
        if (!Files.isRegularFile(indexFile)) {
            return Optional.empty();
        }
        try {
            JsonNode root = JSON.readTree(indexFile.toFile());
            JsonNode page = root.path("questions").path(String.valueOf(no));
            if (page.isInt() && page.asInt() >= 1) {
                return Optional.of(page.asInt() - 1);
            }
        } catch (Exception e) {
            System.out.println("[PaperPage] 读取题页索引失败 " + indexFile.getFileName() + ": " + e.getMessage());
        }
        return Optional.empty();
    }

    /** 逐页扫描文字层定位题号：优先行首「N.」，其次行首「（N）」，最后英语空号「____N____」 */
    private Optional<Integer> findPageInText(Path pdf, int no) {
        Pattern dot = Pattern.compile("(?m)^\\s*" + no + "\\s*[.．、]");
        Pattern bracket = Pattern.compile("(?m)^\\s*[（(]\\s*" + no + "\\s*[)）]");
        Pattern blank = Pattern.compile("_{2,}\\s*" + no + "\\s*_{2,}");
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            int bracketHit = -1;
            int blankHit = -1;
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                String text = pageText(doc, i);
                if (dot.matcher(text).find()) {
                    return Optional.of(i);
                }
                if (bracketHit < 0 && bracket.matcher(text).find()) {
                    bracketHit = i;
                }
                if (blankHit < 0 && blank.matcher(text).find()) {
                    blankHit = i;
                }
            }
            if (bracketHit >= 0) {
                return Optional.of(bracketHit);
            }
            return blankHit >= 0 ? Optional.of(blankHit) : Optional.<Integer>empty();
        } catch (Exception e) {
            System.out.println("[PaperPage] 定位题号页失败: " + e.getMessage());
            return Optional.empty();
        }
    }

    private static String pageText(PDDocument doc, int pageIndex) throws Exception {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setStartPage(pageIndex + 1);
        stripper.setEndPage(pageIndex + 1);
        return stripper.getText(doc);
    }

    /**
     * 文件签名（文件名 + 修改时间 + 大小）：同名 PDF 被替换后缓存键自动失效，
     * 不必重启服务就能读到新原卷。
     */
    private static String signature(Path pdf) {
        try {
            return pdf.getFileName() + "@" + Files.getLastModifiedTime(pdf).toMillis() + ":" + Files.size(pdf);
        } catch (Exception e) {
            return pdf.getFileName().toString();
        }
    }

    private static String encode(String subject) {
        return URLEncoder.encode(subject, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
