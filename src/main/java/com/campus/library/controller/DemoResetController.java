package com.campus.library.controller;

import com.campus.library.exception.ApiException;
import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.DemoResetGuard;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.PurchaseSuggestionService;
import com.campus.library.service.SeedDatasetService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(DemoResetGuard.PATH)
@RequireAction(AuthService.Action.RESET_DEMO)
public class DemoResetController {
    private final DemoResetGuard guard;
    private final SeedDatasetService dataset;
    private final PurchaseSuggestionService purchases;

    public DemoResetController(DemoResetGuard guard, SeedDatasetService dataset,
                               PurchaseSuggestionService purchases) {
        this.guard = guard;
        this.dataset = dataset;
        this.purchases = purchases;
    }

    public record Confirmation(boolean confirm) {}

    private boolean available(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return guard.enabled() && "librarian".equals(AuthInterceptor.currentContext(request).loginName())
                && ("127.0.0.1".equals(remote) || "::1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote))
                && dataset.isLocalDemoDataset();
    }

    @GetMapping
    public Map<String, Boolean> status(HttpServletRequest request) {
        return Map.of("enabled", available(request));
    }

    @PostMapping
    public SeedDatasetService.SeedResult restore(@RequestBody Confirmation body, HttpServletRequest request) {
        if (!guard.ownsResetLock() || !available(request)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "DEMO_RESET_DISABLED",
                    "仅限本机演示馆员恢复已初始化的演示库。");
        }
        if (!body.confirm()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CONFIRM_REQUIRED", "请先确认恢复初始演示数据。");
        }
        var result = dataset.restoreDemoDataset(AuthInterceptor.currentContext(request).actorId());
        guard.resetCommitted();
        purchases.clearDemoState();
        return result;
    }
}
