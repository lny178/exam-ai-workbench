package com.lumen.exam.analysis;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lumen.exam.web.ExamClientKey;

import cn.dev33.satoken.stp.StpUtil;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 答题分析接口。
 *
 * <p>三条路径分工：</p>
 * <ul>
 *   <li>{@code POST /exam/analysis/report}：前端判分完成后上报，落答题记录表；</li>
 *   <li>{@code GET /exam/analysis/me}：用户端看自己的正确率、科目分布和趋势；</li>
 *   <li>{@code GET /exam/analysis/overview}：管理端看全站学情。</li>
 * </ul>
 *
 * <p>这个模块和拍题一样对访客开放，身份靠 {@link ExamClientKey} 区分
 * （登录用户取令牌摘要，匿名访客取 IP+UA 摘要），所以上报的都是「这个人自己的」数据。</p>
 */
@RestController
@RequestMapping("/exam/analysis")
public class ExamAnalysisController {

    private final ExamAnalysisService service;

    public ExamAnalysisController(ExamAnalysisService service) {
        this.service = service;
    }

    /** 上报判分结果；前端一页判完调一次，重复题会被唯一键合并 */
    @PostMapping("/report")
    public Map<String, Object> report(@RequestBody List<Map<String, Object>> items,
                                      HttpServletRequest request) {
        int saved = service.report(ExamClientKey.of(request), items);
        return Map.of("success", true, "saved", saved);
    }

    /** 个人分析：默认看最近 30 天的趋势，总体和科目统计是全量 */
    @GetMapping("/me")
    public Map<String, Object> me(@RequestParam(defaultValue = "30") int days,
                                  HttpServletRequest request) {
        return service.personal(ExamClientKey.of(request), days);
    }

    /** 全站分析，给管理端用；属后台数据，必须登录后才能看 */
    @GetMapping("/overview")
    public Map<String, Object> overview(@RequestParam(defaultValue = "30") int days) {
        StpUtil.checkLogin();
        return service.overview(days);
    }
}
