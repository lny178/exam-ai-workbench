package com.lumen.exam.controller;

import com.lumen.exam.service.PaperFileService;
import com.lumen.exam.service.PaperPageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * 试卷 PDF 文件接口：
 * GET /api/papers/{year}/{subject}                       → 浏览器内预览（inline）
 * GET /api/papers/{year}/{subject}?download=true        → 下载（attachment）
 * GET /api/papers/{year}/{subject}/question/{no}/page   → 题图：第 no 题所在原卷页渲染成 PNG
 */
@RestController
@RequestMapping("/exam/papers")
public class PaperController {

    @Autowired
    private PaperFileService paperFileService;

    @Autowired
    private PaperPageService paperPageService;

    @GetMapping("/{year}/{subject}")
    public ResponseEntity<Resource> paperPdf(@PathVariable int year,
                                             @PathVariable String subject,
                                             @RequestParam(name = "download", defaultValue = "false") boolean download) {
        Optional<Path> pdf = paperFileService.findPdf(year, subject);
        if (pdf.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Path path = pdf.get();
        ContentDisposition disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(path.getFileName().toString(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(new FileSystemResource(path));
    }

    /** 题卡题图：把第 no 题所在的原卷页面渲染为 PNG（原卷为纯文本版或定位失败时 404） */
    @GetMapping("/{year}/{subject}/question/{no}/page")
    public ResponseEntity<byte[]> questionPage(@PathVariable int year,
                                               @PathVariable String subject,
                                               @PathVariable int no) {
        Optional<byte[]> png = paperPageService.renderQuestionPage(year, subject, no);
        if (png.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
                .body(png.get());
    }
}
