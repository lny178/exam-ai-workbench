package com.lumen.common.security.config;

import java.security.SecureRandom;
import java.util.Base64;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.filter.SaServletFilter;
import cn.dev33.satoken.httpauth.basic.SaHttpBasicUtil;
import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.router.SaRouter;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.util.SaResult;
import cn.dev33.satoken.util.SaTokenConsts;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.lumen.common.core.constant.HttpStatus;
import com.lumen.common.core.utils.ServletUtils;
import com.lumen.common.core.utils.SpringUtils;
import com.lumen.common.core.utils.StringUtils;
import com.lumen.common.satoken.utils.LoginHelper;
import com.lumen.common.security.config.properties.SecurityProperties;
import com.lumen.common.security.handler.AllUrlHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 权限安全配置
 *
 */

@Slf4j
@AutoConfiguration
@EnableConfigurationProperties(SecurityProperties.class)
@RequiredArgsConstructor
public class SecurityConfig implements WebMvcConfigurer {

    /** 视为弱口令的默认值，命中时强制改为随机口令 */
    private static final String WEAK_PASSWORD = "123456";

    private final SecurityProperties securityProperties;

    @Value("${sse.path:}")
    private String ssePath;

    /**
     * 注册sa-token的拦截器
     *
     * <p>鉴权策略：只有真正的业务请求（DispatcherType.REQUEST）才进入登录校验，
     * 异步派发与 SSE 长连接依靠显式路径排除（sse.path）放行。
     * 不再使用"上下文为空就跳过校验"的写法——那等于把安全性交给框架内部状态。</p>
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 注册路由拦截器，自定义验证规则
        registry.addInterceptor(new SaInterceptor(handler -> {
            HttpServletRequest request = ServletUtils.getRequest();
            // 异步派发（SSE 完成后容器做的 ASYNC 重派发）不携带 SaToken 上下文，跳过；主请求仍严格校验
            if (request.getDispatcherType() != DispatcherType.REQUEST) {
                return;
            }
            AllUrlHandler allUrlHandler = SpringUtils.getBean(AllUrlHandler.class);
            // 登录验证 -- 排除多个路径
            SaRouter
                // 获取所有的
                .match(allUrlHandler.getUrls())
                // 对未排除的路径进行检查
                .check(() -> {
                    // 检查是否登录 是否有token
                    StpUtil.checkLogin();

                    // 检查 header 与 param 里的 clientid 与 token 里的是否一致
                    String headerCid = request.getHeader(LoginHelper.CLIENT_KEY);
                    String paramCid = ServletUtils.getParameter(LoginHelper.CLIENT_KEY);
                    // getExtra 在 token 未携带该 extra 时返回 null，必须判空，否则 NPE 直接 500
                    Object clientIdExtra = StpUtil.getExtra(LoginHelper.CLIENT_KEY);
                    if (clientIdExtra == null
                        || !StringUtils.equalsAny(clientIdExtra.toString(), headerCid, paramCid)) {
                        // token 无效
                        throw NotLoginException.newInstance(StpUtil.getLoginType(),
                            "-100", "客户端ID与Token不匹配",
                            StpUtil.getTokenValue());
                    }
                });
        })).addPathPatterns("/**")
            // 排除不需要拦截的路径
            .excludePathPatterns(securityProperties.getExcludes())
            .excludePathPatterns(StringUtils.isBlank(ssePath) ? new String[]{"/sse-not-configured/**"} : new String[]{ssePath});
    }

    /**
     * 对 actuator 健康检查接口 做账号密码鉴权
     *
     * <p>凭据缺失、为 null 或仍是默认弱口令时，启动期生成一次性随机口令并打印到日志，
     * 避免 actuator 在"配置漏改"的情况下退化成 null:null 或 123456 可访问。</p>
     */
    @Bean
    public SaServletFilter getSaServletFilter() {
        String username = SpringUtils.getProperty("spring.boot.admin.client.username");
        String password = SpringUtils.getProperty("spring.boot.admin.client.password");
        if (StringUtils.isBlank(username) || "null".equals(username)) {
            username = "ruoyi";
        }
        boolean weak = StringUtils.isBlank(password)
            || "null".equals(password)
            || WEAK_PASSWORD.equals(password);
        if (weak) {
            password = randomPassword();
            log.warn("""
                ============================================================
                Actuator 监控端点未配置有效口令（缺失或仍为默认弱口令），已生成随机口令：
                  username: {}
                  password: {}
                请设置环境变量 MONITOR_PASSWORD 固定该口令，否则每次重启都会变化。
                ============================================================""", username, password);
        }
        final String authUser = username;
        final String authPwd = password;
        return new SaServletFilter()
            .addInclude("/actuator", "/actuator/**")
            .setAuth(obj -> SaHttpBasicUtil.check(authUser + ":" + authPwd))
            .setError(e -> {
                HttpServletResponse response = ServletUtils.getResponse();
                response.setContentType(SaTokenConsts.CONTENT_TYPE_APPLICATION_JSON);
                return SaResult.error(e.getMessage()).setCode(HttpStatus.UNAUTHORIZED);
            });
    }

    /**
     * 生成 18 位 URL 安全随机口令
     */
    private static String randomPassword() {
        byte[] bytes = new byte[14];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

}
