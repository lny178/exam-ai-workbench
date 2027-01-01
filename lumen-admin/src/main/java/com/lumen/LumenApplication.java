package com.lumen;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Lumen 服务端启动入口。
 *
 * <p>主类只负责三件事：登记启动步骤记录器、拉起 Spring 容器、打印启动摘要。
 * 业务装配全部由各模块的自动配置类完成，主类不承载任何业务逻辑。</p>
 */
@SpringBootApplication
public class LumenApplication {

    /** 启动摘要模板：唯一的占位符是启动时间。 */
    private static final String START_SUMMARY = """

            ========================================================
              L U M E N                                  READY
            --------------------------------------------------------
              Started at  : %s
              Port        : 6039
              Health      : /actuator/health
            ========================================================
            """;

    public static void main(String[] args) {
        // 上一次调试进程没退干净会占着端口，让本次启动在初始化 70 秒后抛
        // "Port 6039 was already in use."；先把残留实例清掉，任何启动方式都不会再撞端口
        DevPortGuard.freeIfOccupied(DevPortGuard.resolvePort(args));
        SpringApplication application = new SpringApplication(LumenApplication.class);
        // 缓冲最近 2048 条启动步骤，/actuator/startup 可查各阶段耗时
        application.setApplicationStartup(new BufferingApplicationStartup(2048));
        application.run(args);
        System.out.println(START_SUMMARY.formatted(
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))));
    }
}