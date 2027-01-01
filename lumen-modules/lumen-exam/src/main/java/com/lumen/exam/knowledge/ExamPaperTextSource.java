package com.lumen.exam.knowledge;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/**
 * 试卷文本来源抽象：上层检索器只认「文件名 → 完整 md 文本」Map，不关心文本来自数据库还是资源文件。
 * 对应配置 {@code exam.question-source}：
 * <ul>
 *   <li>{@code mysql}（默认）：从 MySQL 题库表读出拼回；若库内为空自动回退到内置 md，避免系统答不出题</li>
 *   <li>{@code md}：直接从 classpath 下的 docs/*.md 读取（一键退回原文件模式）</li>
 * </ul>
 */
public interface ExamPaperTextSource {

    /** 返回 文件名（如 2025_北京_数学.md）→ 完整原文 */
    Map<String, String> loadTexts();

    /** 来源简短描述，供状态接口展示与日志核对 */
    String description();

    /** 从 classpath:docs 读取内置 md（打进 jar 也能读，不依赖服务器工作目录） */
    @Component
    class ClasspathMd implements ExamPaperTextSource {
        /** classpath 资源运行期不会变，读一次常驻；否则每查一次解析都要把所有 md 全量重读一遍 */
        private volatile Map<String, String> cached;

        @Override
        public Map<String, String> loadTexts() {
            Map<String, String> local = cached;
            if (local == null) {
                synchronized (this) {
                    local = cached;
                    if (local == null) {
                        local = readAll();
                        cached = local;
                    }
                }
            }
            return local;
        }

        private Map<String, String> readAll() {
            Map<String, String> map = new TreeMap<>();
            try {
                Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath*:docs/**/*.md");
                for (Resource r : resources) {
                    String fileName = r.getFilename();
                    if (fileName != null) {
                        try (var in = r.getInputStream()) {
                            map.put(fileName, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("读取 classpath docs 失败", e);
            }
            return map;
        }

        @Override
        public String description() {
            return "classpath-md";
        }
    }

    /** 从 MySQL 题库读取拼回 */
    @Component
    class MySql implements ExamPaperTextSource {
        private final ExamQuestionRepository repository;

        public MySql(ExamQuestionRepository repository) {
            this.repository = repository;
        }

        @Override
        public Map<String, String> loadTexts() {
            return repository.loadAllTexts();
        }

        @Override
        public String description() {
            return "mysql(exam_paper/exam_question)";
        }
    }
}
