package com.lumen.exam.ocr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * OCR 服务客户端：把前端拍的照片转成文字，再交给 Java 侧做「年份 / 科目 / 题号」结构化。
 *
 * <p>这个 OCR 是独立的 Python 进程（FastAPI + RapidOCR），不参与 Maven 构建。
 * 好处是 Java 生态里没有 PaddleOCR 的等价物，用 Python 干这件事最省事；
 * 代价是多一个进程要起，所以这里做了两层保护：</p>
 * <ul>
 *   <li>连不上/超时/返回异常，统一降级成 {@code success=false}，绝不抛到业务层；</li>
 *   <li>超时给到 15 秒，覆盖整页 60 行的场景（实测约 5 秒），留足冷启动余量。</li>
 * </ul>
 *
 * <p>实测性能（本机 8 核，模型常驻后）：单题 16 行 ≈ 3.7s、半页 25 行 ≈ 5.0s、
 * 整页 59 行 ≈ 5.2s。模型首次加载 + onnxruntime 首次推理约多耗 8 秒，
 * 已由 Python 侧启动预热消化掉。</p>
 */
@Component
public class OcrClient {

    private static final Logger log = LoggerFactory.getLogger(OcrClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient httpClient;

    public OcrClient(
            @Value("${exam.ocr.base-url:http://127.0.0.1:8000}") String baseUrl,
            @Value("${exam.ocr.timeout-ms:15000}") long timeoutMs) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        // 连接超时单独设短一点：服务没起时要快速失败去降级，而不是让用户干等 15 秒
        // 强制 HTTP/1.1：JDK 默认会尝试 h2c 升级，uvicorn 不支持，升级失败会表现为空响应体
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    /**
     * 识别一张图片里的全部文字。
     *
     * @param base64 图片 base64，允许带 {@code data:image/png;base64,} 前缀
     * @return 识别结果；任何异常都转成 {@code success=false}，不抛出
     */
    public OcrResult recognize(String base64) {
        String payload = normalizeBase64(base64);
        if (payload.isEmpty()) {
            return OcrResult.failure("图片内容为空");
        }
        long start = System.currentTimeMillis();
        try {
            ObjectNode body = MAPPER.createObjectNode();
            body.put("image", payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/v1/ocr/base64"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long cost = System.currentTimeMillis() - start;

            if (response.statusCode() != 200) {
                log.warn("OCR 服务返回 {}，耗时 {}ms，降级处理", response.statusCode(), cost);
                return OcrResult.failure("OCR 服务返回 " + response.statusCode());
            }

            JsonNode node = MAPPER.readTree(response.body());
            boolean success = node.path("success").asBoolean(false);
            String fullText = node.path("full_text").asText("");
            int lineCount = node.path("line_count").asInt(0);
            long elapsed = node.path("elapsed_ms").asLong(cost);
            List<OcrLine> lines = parseLines(node.path("lines"));

            if (!success || fullText.isBlank()) {
                log.info("OCR 未识别出文字：lines={}，耗时 {}ms，降级处理", lineCount, cost);
                return OcrResult.failure("未识别出文字");
            }
            log.info("OCR 识别成功：{} 行，服务端 {}ms，端到端 {}ms", lineCount, elapsed, cost);
            return OcrResult.ok(fullText, lineCount, lines, elapsed);
        } catch (InterruptedException e) {
            // 恢复中断标记，交由上层决定是否继续
            Thread.currentThread().interrupt();
            return OcrResult.failure("OCR 调用被中断");
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            log.warn("OCR 服务不可用（{}ms）：{}，降级处理", cost, e.toString());
            return OcrResult.failure("OCR 服务不可用：" + e.getMessage());
        }
    }

    /** 探活；Java 侧健康检查或前端「OCR 是否可用」提示时用 */
    public boolean isHealthy() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/health"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return response.statusCode() == 200;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** 把服务返回的 lines 解析成带坐标的实体，供上层做手写答案归属 */
    private List<OcrLine> parseLines(JsonNode linesNode) {
        List<OcrLine> lines = new ArrayList<>();
        if (!linesNode.isArray()) {
            return lines;
        }
        for (JsonNode item : linesNode) {
            List<List<Double>> box = new ArrayList<>();
            for (JsonNode point : item.path("box")) {
                List<Double> coordinates = new ArrayList<>(2);
                coordinates.add(point.path(0).asDouble(0D));
                coordinates.add(point.path(1).asDouble(0D));
                box.add(coordinates);
            }
            lines.add(new OcrLine(item.path("text").asText(""), item.path("score").asDouble(0D), box));
        }
        return lines;
    }

    /** 去掉 data URL 前缀和换行，得到纯 base64 */
    private String normalizeBase64(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        int comma = value.indexOf(',');
        if (comma >= 0 && value.startsWith("data:")) {
            value = value.substring(comma + 1);
        }
        return value.replaceAll("\\s+", "");
    }
}
