package com.campus.library.controller;

import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AnalysisService;
import com.campus.library.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DU-05 借阅榜与专业推荐 REST 接口（INT-03 rank_books / major_recommend）。
 */
@RestController
@RequestMapping("/api/analysis")
public class AnalysisController {

    private final AnalysisService analysisService;

    public AnalysisController(AnalysisService analysisService) {
        this.analysisService = analysisService;
    }

    /**
     * 借阅榜 Top 10：仅图书馆管理员。
     */
    @GetMapping("/ranking")
    @RequireAction(AuthService.Action.VIEW_RANKING)
    public Map<String, Object> borrowRanking() {
        return analysisService.borrowRanking();
    }

    /**
     * 按本人专业推荐：仅学生；取会话本人的 student_id，不接受客户端指定他人。
     */
    @GetMapping("/major-recommendation")
    @RequireAction(AuthService.Action.VIEW_RECOMMENDATION)
    public Map<String, Object> majorRecommendation(HttpServletRequest request) {
        return analysisService.majorRecommendation(AuthInterceptor.currentContext(request));
    }
}
