package com.lumen.common.web.config;

import cn.hutool.core.date.DateTime;
import cn.hutool.core.date.DateUtil;
import com.lumen.common.core.utils.ObjectUtils;
import com.lumen.common.web.handler.GlobalExceptionHandler;
import com.lumen.common.web.interceptor.PlusWebInvokeTimeInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.format.FormatterRegistry;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * 通用配置
 *
 */
@AutoConfiguration
public class ResourcesConfig implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(ResourcesConfig.class);

    /**
     * 允许跨域的前端来源，逗号分隔。
     *
     * <p>原实现固定 {@code allowedOriginPattern("*")} + {@code allowCredentials(true)}：
     * 等于允许任意站点带着用户凭证调本服务，任何一个被挂马的页面都能读走接口数据。
     * 现在默认只放开本地开发端口，线上用 CORS_ALLOWED_ORIGINS 环境变量显式配置。</p>
     */
    @Value("${cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,"
        + "http://localhost:5666,http://127.0.0.1:5666,http://localhost:80,http://127.0.0.1}")
    private String allowedOrigins = "";

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 全局访问性能拦截
        registry.addInterceptor(new PlusWebInvokeTimeInterceptor());
    }

    @Override
    public void addFormatters(FormatterRegistry registry) {
        // 全局日期格式转换配置
        registry.addConverter(String.class, Date.class, source -> {
            DateTime parse = DateUtil.parse(source);
            if (ObjectUtils.isNull(parse)) {
                return null;
            }
            return parse.toJdkDate();
        });
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
    }

    /**
     * 跨域配置
     */
    @Bean
    public CorsFilter corsFilter() {
        CorsConfiguration config = new CorsConfiguration();
        List<String> origins = parseOrigins(allowedOrigins);
        if (origins.contains("*")) {
            // 通配来源在规范上与 allowCredentials 互斥，浏览器本身也会拒绝；
            // 这里显式关掉凭证，并提示改用白名单，避免"看起来配了其实不安全"。
            config.addAllowedOriginPattern("*");
            config.setAllowCredentials(false);
            log.warn("cors.allowed-origins 配置为 *，已自动关闭 allowCredentials。"
                + "需要使用登录凭证跨域时请配置具体来源，例如 https://ai.example.com");
        } else {
            origins.forEach(config::addAllowedOriginPattern);
            config.setAllowCredentials(true);
            log.info("CORS 允许来源: {}", origins);
        }
        // 设置访问源请求头
        config.addAllowedHeader("*");
        // 设置访问源请求方法
        config.addAllowedMethod("*");
        // 允许前端读取下载文件名（导出接口需要）
        config.addExposedHeader("Content-Disposition");
        // 有效期 1800秒
        config.setMaxAge(1800L);
        // 添加映射路径，拦截一切请求
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        // 返回新的CorsFilter
        return new CorsFilter(source);
    }

    private List<String> parseOrigins(String raw) {
        List<String> origins = new ArrayList<>();
        if (raw == null) {
            return origins;
        }
        for (String part : raw.split(",")) {
            String origin = part.trim();
            if (!origin.isEmpty()) {
                origins.add(origin);
            }
        }
        return origins;
    }

    /**
     * 全局异常处理器
     */
    @Bean
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }
}
