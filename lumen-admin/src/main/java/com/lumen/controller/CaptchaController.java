package com.lumen.controller;

import cn.dev33.satoken.annotation.SaIgnore;
import cn.hutool.captcha.AbstractCaptcha;
import cn.hutool.captcha.generator.CodeGenerator;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.lumen.common.core.constant.Constants;
import com.lumen.common.core.constant.GlobalConstants;
import com.lumen.common.core.domain.R;
import com.lumen.common.core.utils.SpringUtils;
import com.lumen.common.core.utils.StringUtils;
import com.lumen.common.core.utils.reflect.ReflectUtils;
import com.lumen.common.mail.config.properties.MailProperties;
import com.lumen.common.mail.utils.MailUtils;
import com.lumen.common.ratelimiter.annotation.RateLimiter;
import com.lumen.common.ratelimiter.enums.LimitType;
import com.lumen.common.redis.utils.RedisUtils;
import com.lumen.common.web.config.properties.CaptchaProperties;
import com.lumen.common.web.enums.CaptchaType;
import org.dromara.sms4j.api.SmsBlend;
import org.dromara.sms4j.api.entity.SmsResponse;
import org.dromara.sms4j.core.factory.SmsFactory;
import com.lumen.system.domain.vo.CaptchaVo;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.core.env.Environment;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.LinkedHashMap;

/**
 * 验证码操作处理
 *
 */
@SaIgnore
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
public class CaptchaController {

    private final CaptchaProperties captchaProperties;
    private final MailProperties mailProperties;
    private final Environment environment;

    /**
     * 短信验证码
     *
     * @param phonenumber 用户手机号
     */
    @RateLimiter(key = "#phonenumber", time = 60, count = 1)
    @GetMapping("/resource/sms/code")
    public R<LinkedHashMap<String, String>> smsCode(@NotBlank(message = "{user.phonenumber.not.blank}") String phonenumber) {
        String key = GlobalConstants.CAPTCHA_CODE_KEY + phonenumber;
        String code = RandomUtil.randomNumbers(4);
        RedisUtils.setCacheObject(key, code, Duration.ofMinutes(Constants.CAPTCHA_EXPIRATION));

        LinkedHashMap<String, String> result = new LinkedHashMap<>(2);
        boolean smsConfigured = isSmsConfigured();
        result.put("demo", smsConfigured ? "false" : "true");
        if (!smsConfigured) {
            // 未配置短信服务商时，本地缓存演示验证码，不真实发送；正式环境配置 accessKey/签名/模板后走下面短信链路
            result.put("code", code);
            return R.ok(result);
        }

        // 验证码模板id 自行处理 (查数据库或写死均可)
        String templateId = "";
        LinkedHashMap<String, String> map = new LinkedHashMap<>(1);
        map.put("code", code);
        SmsBlend smsBlend = SmsFactory.getSmsBlend("config1");
        SmsResponse smsResponse = smsBlend.sendMessage(phonenumber, templateId, map);
        if (!smsResponse.isSuccess()) {
            log.error("验证码短信发送异常 => {}", smsResponse);
            return R.fail(smsResponse.getData().toString());
        }
        return R.ok(result);
    }

    /**
     * 判断当前 yaml 中是否填了真实短信服务商凭据；未填则走本地演示缓存。
     */
    private boolean isSmsConfigured() {
        // 直接读配置：sms4j 3.3.5 的 SmsBlend 接口没有 getConfig()，拿不到凭据就判为未配置
        String accessKeyId = environment.getProperty("sms.blends.config1.access-key-id");
        String accessKeySecret = environment.getProperty("sms.blends.config1.access-key-secret");
        return StringUtils.isNotBlank(accessKeyId)
            && !"您的accessKey".equals(accessKeyId.trim())
            && StringUtils.isNotBlank(accessKeySecret)
            && !"您的accessKeySecret".equals(accessKeySecret.trim());
    }

    /**
     * 邮箱验证码
     *
     * @param email 邮箱
     */
    @GetMapping("/resource/email/code")
    public R<LinkedHashMap<String, String>> emailCode(@NotBlank(message = "{user.email.not.blank}") String email) {
        boolean smtpEnabled = Boolean.TRUE.equals(mailProperties.getEnabled());
        String code = smtpEnabled
            ? SpringUtils.getAopProxy(this).emailCodeImpl(email)
            : offlineEmailCode(email);
        LinkedHashMap<String, String> result = new LinkedHashMap<>(2);
        result.put("demo", smtpEnabled ? "false" : "true");
        // 仅在未配置 SMTP 的本地演示模式下回显验证码；开启真实邮件后不返回明码
        if (!smtpEnabled) {
            result.put("code", code);
        }
        return R.ok(result);
    }

    /**
     * 邮箱验证码
     * 独立方法避免验证码关闭之后仍然走限流
     */
    @RateLimiter(key = "#email", time = 60, count = 1)
    public String emailCodeImpl(String email) {
        String code = offlineEmailCode(email);
        MailUtils.sendText(email, "登录验证码", "您本次验证码为：" + code + "，有效性为" + Constants.CAPTCHA_EXPIRATION + "分钟，请尽快填写。");
        return code;
    }

    /**
     * 本地未配置 SMTP 时生成验证码并写入缓存，不真实发邮件。
     */
    private String offlineEmailCode(String email) {
        String code = RandomUtil.randomNumbers(4);
        RedisUtils.setCacheObject(GlobalConstants.CAPTCHA_CODE_KEY + email, code, Duration.ofMinutes(Constants.CAPTCHA_EXPIRATION));
        return code;
    }

    /**
     * 生成验证码
     */
    @GetMapping("/auth/code")
    public R<CaptchaVo> getCode() {
        boolean captchaEnabled = captchaProperties.getEnable();
        if (!captchaEnabled) {
            CaptchaVo captchaVo = new CaptchaVo();
            captchaVo.setCaptchaEnabled(false);
            return R.ok(captchaVo);
        }
        return R.ok(SpringUtils.getAopProxy(this).getCodeImpl());
    }

    /**
     * 生成验证码
     * 独立方法避免验证码关闭之后仍然走限流
     */
    @RateLimiter(time = 60, count = 10, limitType = LimitType.IP)
    public CaptchaVo getCodeImpl() {
        // 保存验证码信息
        String uuid = IdUtil.simpleUUID();
        String verifyKey = GlobalConstants.CAPTCHA_CODE_KEY + uuid;
        // 生成验证码
        CaptchaType captchaType = captchaProperties.getType();
        CodeGenerator codeGenerator;
        if (CaptchaType.MATH == captchaType) {
            codeGenerator = ReflectUtils.newInstance(captchaType.getClazz(), captchaProperties.getNumberLength(), false);
        } else {
            codeGenerator = ReflectUtils.newInstance(captchaType.getClazz(), captchaProperties.getCharLength());
        }
        AbstractCaptcha captcha = SpringUtils.getBean(captchaProperties.getCategory().getClazz());
        captcha.setGenerator(codeGenerator);
        captcha.createCode();
        // 如果是数学验证码，使用SpEL表达式处理验证码结果
        String code = captcha.getCode();
        if (CaptchaType.MATH == captchaType) {
            ExpressionParser parser = new SpelExpressionParser();
            Expression exp = parser.parseExpression(StringUtils.remove(code, "="));
            code = exp.getValue(String.class);
        }
        RedisUtils.setCacheObject(verifyKey, code, Duration.ofMinutes(Constants.CAPTCHA_EXPIRATION));
        CaptchaVo captchaVo = new CaptchaVo();
        captchaVo.setUuid(uuid);
        captchaVo.setImg(captcha.getImageBase64());
        return captchaVo;
    }

}
