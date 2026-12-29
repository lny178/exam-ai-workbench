package com.lumen.exam.controller;

import com.lumen.exam.chat.ExamQuizExplainService;
import com.lumen.exam.chat.ExamQuizService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 智能测评组卷：
 * GET /exam/quiz/generate?mode=assessment&count=10&year=2025&subject=数学
 * 题目与标准答案来自近十年北京高考真题原卷，不编题；原卷无解析的题可按需补一段 AI 解析（单独标注）。
 */
@RestController
@RequestMapping("/exam/quiz")
public class ExamQuizController {

    private final ExamQuizService quizService;
    private final ExamQuizExplainService explainService;

    public ExamQuizController(ExamQuizService quizService, ExamQuizExplainService explainService) {
        this.quizService = quizService;
        this.explainService = explainService;
    }

    @GetMapping("/generate")
    public Map<String, Object> generate(
            @RequestParam(value = "mode", defaultValue = "assessment") String mode,
            @RequestParam(value = "year", required = false) Integer year,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "count", defaultValue = "10") Integer count,
            @RequestParam(value = "seed", required = false) Long seed,
            @RequestParam(value = "types", required = false) String types) {
        return quizService.generate(mode, year, subject, count, seed, types);
    }

    @GetMapping("/options")
    public Map<String, Object> options() {
        return Map.of("years", quizService.availableYears(), "subjects", quizService.availableSubjects());
    }

    /** 各学科×年份真正可组卷的题量矩阵，供前端提前置灰没有数据的范围 */
    @GetMapping("/availability")
    public Map<String, Object> availability() {
        return quizService.availability();
    }

    /** 按年份+科目+题号直接定位原题与标准答案：纯查库，几十毫秒返回，不走模型 */
    @GetMapping("/lookup")
    public Map<String, Object> lookup(
            @RequestParam(value = "year", required = false) Integer year,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "questionNo", required = false) Integer questionNo) {
        return quizService.lookup(year, subject, questionNo);
    }

    /** 原卷未附解析的真题，按需补一段 AI 解析（只讲解，不改题干与标准答案） */
    @PostMapping("/explain")
    public Map<String, Object> explain(@RequestBody Map<String, Object> body) {
        Integer year = asInt(body.get("year"));
        Integer no = asInt(body.get("questionNo"));
        Object subject = body.get("subject");
        return explainService.explain(year, subject == null ? null : String.valueOf(subject), no);
    }

    private Integer asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        }
        catch (NumberFormatException e) {
            return null;
        }
    }
}
