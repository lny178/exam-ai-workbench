package com.lumen.exam.crawler;

/**
 * 官网政策文章。
 *
 * @param id          文章 ID
 * @param sourceName  来源站点，如「北京教育考试院」
 * @param category    栏目，如「通知公告」
 * @param title       标题
 * @param url         原文地址
 * @param publishDate 发布日期
 * @param excerpt     正文摘要（前 900 字），给模型做依据
 * @param score       全文检索相关度，LIKE 兜底时为 0
 */
public record CrawlerArticle(
        long id,
        String sourceName,
        String category,
        String title,
        String url,
        String publishDate,
        String excerpt,
        double score) {
}
