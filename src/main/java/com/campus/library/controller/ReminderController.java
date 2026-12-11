package com.campus.library.controller;

import com.campus.library.service.AuthService;
import com.campus.library.service.ReminderService;
import com.campus.library.security.RequireAction;
import com.campus.library.config.AppProperties;
import com.campus.library.exception.ApiException;
import com.campus.library.service.CloudQuotaService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/reminders")
public class ReminderController {

    private final ReminderService reminderService;
    private final AppProperties appProperties;
    private final CloudQuotaService cloudQuotaService;

    public ReminderController(
            ReminderService reminderService,
            AppProperties appProperties,
            CloudQuotaService cloudQuotaService) {
        this.reminderService = reminderService;
        this.appProperties = appProperties;
        this.cloudQuotaService = cloudQuotaService;
    }

    /**
     * 管理员手动触发逾期提醒
     */
    @PostMapping("/overdue/run")
    @RequireAction(AuthService.Action.MANAGE_REMINDERS)
    public Map<String, Object> generateOverdueReminders() {
        int acceptedCount = reminderService.generateOverdueReminders();

        return Map.of(
                "status", "success",
                "acceptedCount", acceptedCount
        );
    }

    /**
     * FunctionGraph 第一阶段：获取提醒候选记录
     */
    @PostMapping("/overdue/candidates")
    public Map<String, Object> getCandidates(
            @RequestHeader(value = "X-Reminder-Token", required = false)
            String token) {

        validateCallbackToken(token);

        if (!cloudQuotaService.tryConsume()) {
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "CLOUD_QUOTA_EXHAUSTED",
                    "本月云服务调用额度已耗尽"
            );
        }

        ReminderService.CandidateResult result =
                reminderService.getCandidates();

        return Map.of(
                "status", "success",
                "today", result.today(),
                "clockVersion", result.clockVersion(),
                "dueLoanIds", result.dueLoanIds()
        );
    }

    /**
     * FunctionGraph 第二阶段：应用提醒标记
     */
    @PostMapping("/overdue/apply")
    public Map<String, Object> applyMarks(
            @RequestHeader(value = "X-Reminder-Token", required = false)
            String token,
            @RequestBody ApplyRequest request) {

        validateCallbackToken(token);

        int acceptedCount = reminderService.applyMarks(
                request.today(),
                request.clockVersion(),
                request.dueLoanIds()
        );

        return Map.of(
                "status", "success",
                "acceptedCount", acceptedCount
        );
    }

    /**
     * 原有 FunctionGraph 回调入口，暂时保留兼容
     */
    @PostMapping("/overdue/callback")
    public Map<String, Object> functionGraphCallback(
            @RequestHeader(value = "X-Reminder-Token", required = false)
            String token) {

        validateCallbackToken(token);

        if (!cloudQuotaService.tryConsume()) {
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "CLOUD_QUOTA_EXHAUSTED",
                    "本月云服务调用额度已耗尽"
            );
        }

        int acceptedCount = reminderService.generateOverdueReminders();

        return Map.of(
                "status", "success",
                "acceptedCount", acceptedCount
        );
    }

    /**
     * 验证 FunctionGraph 回调密钥
     */
    private void validateCallbackToken(String token) {

        String secret = appProperties.getReminder().getCallbackSecret();

        if (secret == null || secret.isBlank()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "CALLBACK_NOT_CONFIGURED",
                    "逾期提醒回调密钥尚未配置"
            );
        }

        if (token == null || !MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8),
                secret.getBytes(StandardCharsets.UTF_8))) {

            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "INVALID_CALLBACK_TOKEN",
                    "回调密钥无效"
            );
        }
    }

    /**
     * 第二阶段请求参数
     */
    public record ApplyRequest(
            LocalDate today,
            Long clockVersion,
            List<Long> dueLoanIds) {
    }
}