package com.lumen.exam.wrongbook;

import java.util.List;
import java.util.Map;

import cn.dev33.satoken.stp.StpUtil;
import jakarta.servlet.http.HttpServletRequest;
import com.lumen.exam.web.ExamClientKey;
import com.lumen.exam.wrongbook.domain.WrongBookItem;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 高考错题本接口。
 *
 * <p>数据按「登录账号」隔离（同一账号在任何设备、重新登录后看到的都是自己的错题），因此这几条接口需要登录；
 * 对话、组卷等只读接口仍然免登录可用。</p>
 *
 * <ul>
 *   <li>POST   /exam/wrong-book/submit          交卷后批量上报错题（重复题累加次数）</li>
 *   <li>GET    /exam/wrong-book/list            分页列表，可按 mastered=0/1 过滤</li>
 *   <li>GET    /exam/wrong-book/stats           总数 / 待复习 / 按科目分布</li>
 *   <li>POST   /exam/wrong-book/{id}/mastered   标记已掌握或撤回</li>
 *   <li>DELETE /exam/wrong-book/{id}            删除一道错题</li>
 * </ul>
 */
@RestController
@RequestMapping("/exam/wrong-book")
public class ExamWrongBookController {

    private final ExamWrongBookService service;

    public ExamWrongBookController(ExamWrongBookService service) {
        this.service = service;
    }

    /** 交卷上报体：一次提交本次答错的题目（最多 30 条） */
    public record SubmitRequest(List<WrongBookItem> items) {
    }

    @PostMapping("/submit")
    public Map<String, Object> submit(HttpServletRequest request, @RequestBody SubmitRequest body) {
        List<WrongBookItem> items = body == null ? null : body.items();
        int added = service.submit(ownerKey(request), items);
        int total = items == null ? 0 : items.size();
        return Map.of("added", added, "submitted", total, "updated", Math.max(0, total - added));
    }

    @GetMapping("/list")
    public Map<String, Object> list(HttpServletRequest request,
                                    @RequestParam(value = "pageNum", defaultValue = "1") int pageNum,
                                    @RequestParam(value = "pageSize", defaultValue = "10") int pageSize,
                                    @RequestParam(value = "mastered", required = false) Integer mastered) {
        return service.list(ownerKey(request), pageNum, pageSize, mastered);
    }

    @GetMapping("/stats")
    public Map<String, Object> stats(HttpServletRequest request) {
        return service.stats(ownerKey(request));
    }

    @PostMapping("/{id}/mastered")
    public Map<String, Object> mastered(HttpServletRequest request,
                                        @PathVariable("id") Long id,
                                        @RequestParam(value = "mastered", defaultValue = "true") boolean mastered) {
        boolean ok = service.markMastered(ownerKey(request), id, mastered);
        return ok ? Map.of("success", true) : Map.of("success", false, "msg", "错题不存在或已被删除");
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> remove(HttpServletRequest request, @PathVariable("id") Long id) {
        boolean ok = service.remove(ownerKey(request), id);
        return ok ? Map.of("success", true) : Map.of("success", false, "msg", "错题不存在或已被删除");
    }

    /**
     * 错题归属：优先用登录账号 ID（同一账号换浏览器、重新登录都还是自己的错题本），
     * 未登录等异常情况退回访问者摘要，保证接口不会因为取不到登录态直接 500。
     */
    private static String ownerKey(HttpServletRequest request) {
        try {
            Object loginId = StpUtil.getLoginIdDefaultNull();
            if (loginId != null && !String.valueOf(loginId).isBlank()) {
                return "u" + loginId;
            }
        }
        catch (Exception ignored) {
            // Sa-Token 未初始化/Redis 会话不可用时走下面的兜底
        }
        return ExamClientKey.of(request);
    }
}
