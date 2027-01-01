package com.lumen.exam.crawler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 政策文章检索客户端：把用户问的政策类问题，拿去爬虫服务的文章库里找官方原文。
 *
 * <p>补的是题库的一个结构性缺口：真题库只收录试卷和题目，用户问
 * 「2026 北京高考报名什么时候开始」这类政策问题时，题库必然检索不到，
 * 原来的链路会直接拒答。政策信息在考试院官网的通知里，由爬虫服务每天抓进库。</p>
 *
 * <p>和 {@link com.lumen.exam.ocr.OcrClient} 一样是 Python 独立进程，
 * 所以这层必须做降级保护：连不上就返回空列表，业务层退回到原来的「未收录」答复，
 * 绝不让政策检索失败影响真题问答。</p>
 */
@Component
public class CrawlerClient {

    private static final Logger log = LoggerFactory.getLogger(CrawlerClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient httpClient;

    public CrawlerClient(
            @Value("${exam.crawler.base-url:http://127.0.0.1:8001}") String baseUrl,
            @Value("${exam.crawler.timeout-ms:3000}") long timeoutMs) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    /**
     * 按问题检索政策文章。
     *
     * @param question 用户的原始问句，交给 ngram 全文索引做匹配
     * @param limit    最多返回几条，给模型做上下文不宜太多
     * @return 命中的文章；服务不可用时返回空列表，不抛异常
     */
    public List<CrawlerArticle> search(String question, int limit) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String encoded = URLEncoder.encode(question, StandardCharsets.UTF_8).replace("+", "%20");
        return fetch("/articles?keyword=" + encoded + "&limit=" + limit, "政策检索「" + question + "」");
    }

    /**
     * 取官网最近发布的政策文件。
     *
     * <p>用户问「今年高考政策是」这种没有具体事项的宽泛问题，全文相似度排出来的
     * 往往是一篇不相干的招生公告（「高考」两个字哪篇都有），不如直接给最新文件，
     * 让模型概括近期重点。</p>
     *
     * @param limit 最多几篇，宽泛问题给 5 篇够模型归纳了
     * @return 按发布时间倒序；服务不可用时返回空列表
     */
    public List<CrawlerArticle> latest(int limit) {
        return fetch("/articles?mode=latest&limit=" + limit, "最近政策");
    }

    private List<CrawlerArticle> fetch(String path, String logLabel) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(timeout)
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                log.warn("{} 返回 {}，按无命中处理", logLabel, response.statusCode());
                return List.of();
            }

            JsonNode root = MAPPER.readTree(response.body());
            JsonNode articles = root.path("articles");
            List<CrawlerArticle> result = new ArrayList<>();
            for (JsonNode item : articles) {
                result.add(new CrawlerArticle(
                        item.path("id").asLong(),
                        item.path("source_name").asText(""),
                        item.path("category").asText(""),
                        item.path("title").asText(""),
                        item.path("url").asText(""),
                        item.path("publish_date").asText(""),
                        item.path("excerpt").asText(""),
                        item.path("score").asDouble(0D)));
            }
            log.info("{} 命中 {} 条", logLabel, result.size());
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (Exception e) {
            log.warn("{} 服务不可用：{}，按无命中处理", logLabel, e.toString());
            return List.of();
        }
    }

    /** 探活，供运维排查用 */
    public boolean isHealthy() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/health"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
