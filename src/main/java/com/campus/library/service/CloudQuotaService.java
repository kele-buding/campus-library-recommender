package com.campus.library.service;

import com.campus.library.config.AppProperties;
import java.time.YearMonth;
import java.time.ZoneId;
import org.springframework.stereotype.Service;

@Service
public class CloudQuotaService {

    private final AppProperties appProperties;

    private YearMonth budgetMonth =
            YearMonth.now(ZoneId.of("Asia/Shanghai"));
    private int monthlyRequests = 0;

    public CloudQuotaService(AppProperties appProperties) {
        this.appProperties = appProperties;
    }

    /**
     * 尝试消耗一次云服务额度。
     * 成功返回 true，额度不足返回 false。
     */
    public synchronized boolean tryConsume() {
        refreshMonthIfNecessary();

        int limit = appProperties.getCloud().getMonthlyBudgetLimit();

        if (monthlyRequests >= limit) {
            return false;
        }

        monthlyRequests++;
        return true;
    }

    /**
     * 获取当前月份额度使用情况。
     */
    public synchronized QuotaStatus getStatus() {
        refreshMonthIfNecessary();

        int limit = Math.max(
                0,
                appProperties.getCloud().getMonthlyBudgetLimit()
        );

        int remaining = Math.max(0, limit - monthlyRequests);

        return new QuotaStatus(
                limit,
                monthlyRequests,
                remaining,
                monthlyRequests >= limit
        );
    }

    private void refreshMonthIfNecessary() {
        YearMonth currentMonth =
                YearMonth.now(ZoneId.of("Asia/Shanghai"));

        if (!currentMonth.equals(budgetMonth)) {
            budgetMonth = currentMonth;
            monthlyRequests = 0;
        }
    }

    public record QuotaStatus(
            int monthlyLimit,
            int used,
            int remaining,
            boolean exhausted
    ) {
    }
}