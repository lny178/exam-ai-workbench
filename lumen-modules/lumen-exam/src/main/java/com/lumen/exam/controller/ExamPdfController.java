package com.lumen.exam.controller;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import com.lumen.common.core.exception.ServiceException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 拍题判分：上传 PDF 试卷后，服务端用 PDFBox 把指定页渲染成 JPEG 返回，
 * 前端拿到图片后直接复用现有的视觉识图 + 真题库检索流程。
 *
 * <p>该接口免登录开放，因此对"渲染成本"做四道硬约束（否则一个构造过的 PDF 就能把堆打满）：
 * <ol>
 *   <li>文件大小 ≤ 30MB，且必须是 %PDF 头；</li>
 *   <li>页数 ≤ {@value #MAX_PAGES} 页，单页物理尺寸 ≤ {@value #MAX_PAGE_SIDE_PT} pt；</li>
 *   <li>渲染像素总量 ≤ {@value #MAX_PIXELS}（超出则自动降 DPI，最低 72）；</li>
 *   <li>并发渲染 ≤ 2，单次渲染超时 15s，超时立即返回 504 而不是挂住线程。</li>
 * </ol>
 */
@RestController
@RequestMapping("/exam/pdf")
public class ExamPdfController {

    /** 渲染 DPI：200 可看清整页小字、英语作文题与手写字母，再交给前端视觉识图 */
    private static final int RENDER_DPI = 200;
    /** 降级时的最低 DPI */
    private static final int MIN_DPI = 72;
    private static final long MAX_PDF_BYTES = 30L * 1024 * 1024;
    /** 允许的最大页数（试卷通常 4—12 页，60 页足够覆盖扫描合集） */
    private static final int MAX_PAGES = 60;
    /** 单页物理边长上限（pt）：约 A2 尺寸，超过视为异常稿件 */
    private static final float MAX_PAGE_SIDE_PT = 1700f;
    /** 单页渲染像素上限（约 40MP，A3@200DPI 约 7.8MP，余量充足） */
    private static final long MAX_PIXELS = 40_000_000L;
    /** 允许同时渲染的数量与单次超时 */
    private static final int MAX_CONCURRENT_RENDER = 2;
    private static final long RENDER_TIMEOUT_SECONDS = 15L;

    private static final Semaphore RENDER_SLOTS = new Semaphore(MAX_CONCURRENT_RENDER);
    private static final ExecutorService RENDER_POOL = Executors.newFixedThreadPool(
        MAX_CONCURRENT_RENDER, r -> {
            Thread t = new Thread(r, "exam-pdf-render");
            t.setDaemon(true);
            return t;
        });

    @PostMapping(value = "/page", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> renderPage(@RequestParam("file") MultipartFile file,
                                          @RequestParam(value = "page", defaultValue = "1") int page) throws Exception {
        if (file == null || file.isEmpty()) {
            throw new ServiceException("请选择要上传的 PDF 文件");
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        if (!name.toLowerCase().endsWith(".pdf") && !"application/pdf".equalsIgnoreCase(file.getContentType())) {
            throw new ServiceException("仅支持上传 PDF 文件");
        }
        if (file.getSize() > MAX_PDF_BYTES) {
            throw new ServiceException("PDF 不能超过 30 MB");
        }
        byte[] bytes = file.getBytes();
        if (!looksLikePdf(bytes)) {
            throw new ServiceException("文件内容不是合法的 PDF");
        }

        if (!RENDER_SLOTS.tryAcquire()) {
            throw new ServiceException("当前解析人数较多，请稍后重试");
        }
        try {
            Future<Map<String, Object>> future = RENDER_POOL.submit(renderTask(bytes, page));
            return future.get(RENDER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new ServiceException("PDF 渲染超时，请换一份文件或降低页数后重试");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceException("PDF 渲染被中断，请重试");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ServiceException se) {
                throw se;
            }
            throw new ServiceException("PDF 渲染失败：" + (cause == null ? "未知错误" : cause.getMessage()));
        } finally {
            RENDER_SLOTS.release();
        }
    }

    private Callable<Map<String, Object>> renderTask(byte[] bytes, int page) {
        return () -> {
            // 大文件用临时文件承载解析内存，避免整本 PDF 常驻堆（PDFBox 3 用 StreamCacheCreateFunction 取代 MemoryUsageSetting）
            try (PDDocument document = Loader.loadPDF(new RandomAccessReadBuffer(bytes), "",
                    IOUtils.createTempFileOnlyStreamCache())) {
                int totalPages = document.getNumberOfPages();
                if (totalPages <= 0) {
                    throw new ServiceException("PDF 没有可显示的页面");
                }
                if (totalPages > MAX_PAGES) {
                    throw new ServiceException("PDF 页数超过 " + MAX_PAGES + " 页，请拆分后再上传");
                }
                int targetPage = Math.min(Math.max(page, 1), totalPages);
                PDPage pdPage = document.getPage(targetPage - 1);
                PDRectangle box = pdPage.getCropBox() != null ? pdPage.getCropBox() : pdPage.getMediaBox();
                float widthPt = Math.max(1f, box.getWidth());
                float heightPt = Math.max(1f, box.getHeight());
                if (widthPt > MAX_PAGE_SIDE_PT || heightPt > MAX_PAGE_SIDE_PT) {
                    throw new ServiceException("单页尺寸异常（" + Math.round(widthPt) + "×"
                        + Math.round(heightPt) + " pt），请确认为常规试卷页面");
                }

                int dpi = safeDpi(widthPt, heightPt);
                PDFRenderer renderer = new PDFRenderer(document);
                renderer.setSubsamplingAllowed(true);
                BufferedImage image = renderer.renderImageWithDPI(targetPage - 1, dpi, ImageType.RGB);

                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(image, "jpg", out);

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("page", targetPage);
                result.put("totalPages", totalPages);
                result.put("dpi", dpi);
                result.put("width", image.getWidth());
                result.put("height", image.getHeight());
                result.put("imageBase64", Base64.getEncoder().encodeToString(out.toByteArray()));
                return result;
            }
        };
    }

    /**
     * 在像素预算内选择 DPI：正常 A4/A3 走 200DPI，超限则等比降级到 72DPI 下限。
     */
    private static int safeDpi(float widthPt, float heightPt) {
        double maxDpi = Math.sqrt(MAX_PIXELS / ((double) widthPt * heightPt)) * 72.0d;
        if (maxDpi >= RENDER_DPI) {
            return RENDER_DPI;
        }
        return (int) Math.max(MIN_DPI, Math.floor(maxDpi));
    }

    private static boolean looksLikePdf(byte[] bytes) {
        return bytes.length > 4
            && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F';
    }
}
