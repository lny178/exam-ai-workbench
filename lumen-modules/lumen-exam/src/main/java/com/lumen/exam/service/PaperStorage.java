package com.lumen.exam.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * 试卷资料根目录的统一配置入口。
 *
 * <p>本地开发默认读取项目下的 {@code doc/北京高考真题PDF}；部署到服务器时通过
 * {@code exam.paper-root} 指向外部数据目录（如 {@code /opt/ai-code-helper/papers}），
 * 该目录需包含两个卷库子目录与 {@code page-index} 题页索引目录。
 */
@Component
public class PaperStorage {

    private final Path root;

    /** 供单元测试使用，默认指向项目内的试卷目录 */
    public PaperStorage() {
        this(System.getProperty("exam.paper-root", "doc/北京高考真题PDF"));
    }

    @Autowired
    public PaperStorage(@Value("${exam.paper-root:doc/北京高考真题PDF}") String paperRoot) {
        this.root = Path.of(paperRoot);
    }

    public Path root() {
        return root;
    }

    /** 2017—2019 文理分科卷库 */
    public Path preDir() {
        return root.resolve("01_新高考前_2017-2019_文理分科卷库");
    }

    /** 2020—2026 不分科卷库 */
    public Path postDir() {
        return root.resolve("02_新高考后_2020-2026_不分科卷库");
    }

    /** 扫描件题页索引目录：page-index/年份_北京_科目.json */
    public Path indexDir() {
        return root.resolve("page-index");
    }
}
