package com.campus.library.controller;

import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.SimilarRecommendationService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DU-08 相似借阅推荐与依据导出 REST 接口（INT-03 similar_recommend / export_basis）。
 *
 * GET /api/recommendations/similar
 * GET /api/recommendations/similar/{snapshotId}/export
 */
@RestController
@RequestMapping("/api/recommendations")
public class RecommendationController {

    private static final MediaType CSV_UTF8 = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final SimilarRecommendationService recommendationService;

    public RecommendationController(SimilarRecommendationService recommendationService) {
        this.recommendationService = recommendationService;
    }

    @GetMapping("/similar")
    @RequireAction(AuthService.Action.VIEW_RECOMMENDATION)
    public Map<String, Object> similarRecommendation(HttpServletRequest request) {
        return recommendationService.similarRecommendation(AuthInterceptor.currentContext(request));
    }

    @GetMapping("/similar/{snapshotId}/export")
    @RequireAction(AuthService.Action.VIEW_RECOMMENDATION)
    public ResponseEntity<byte[]> exportBasis(
            @PathVariable UUID snapshotId,
            HttpServletRequest request
    ) {
        SimilarRecommendationService.CsvFile csv = recommendationService.exportBasis(
                AuthInterceptor.currentContext(request).actorId(), snapshotId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + csv.filename() + "\"")
                .contentType(CSV_UTF8)
                .body(csv.content());
    }
}
