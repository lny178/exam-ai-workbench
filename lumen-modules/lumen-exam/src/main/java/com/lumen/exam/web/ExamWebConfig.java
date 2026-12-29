package com.lumen.exam.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 高考模块 Web 层装配：给免登录接口挂上限流拦截器。
 *
 * <p>只拦"会消耗服务端资源"的路径；真题 PDF 静态下载（/exam/papers/**）与状态查询
 * （/exam/status）保持完全放行，因为它们是纯静态读取，不放行会影响页面首屏体验。</p>
 */
@Configuration
public class ExamWebConfig implements WebMvcConfigurer {

    private final ExamRateLimitInterceptor rateLimitInterceptor;

    public ExamWebConfig(ExamRateLimitInterceptor rateLimitInterceptor) {
        this.rateLimitInterceptor = rateLimitInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(rateLimitInterceptor)
            .addPathPatterns(
                "/exam/chat",
                "/exam/quiz/**",
                "/exam/pdf/**",
                "/exam/page/**",
                // 错题本是登录后的写接口，但一次交卷就是一批读写，仍按普通接口配额挡一下脚本刷库
                "/exam/wrong-book/**")
            .excludePathPatterns(
                "/exam/papers/**",
                "/exam/status");
    }
}
