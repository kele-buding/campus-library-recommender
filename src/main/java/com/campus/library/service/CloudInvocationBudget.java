package com.campus.library.service;

import com.campus.library.config.AppProperties;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CloudInvocationBudget {
    private static final ZoneId BILLING_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;
    private final AppProperties properties;

    public CloudInvocationBudget(JdbcTemplate jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reserve() {
        int limit = properties.getCloud().getMonthlyBudgetLimit();
        if (limit <= 0) {
            return false;
        }
        LocalDate month = LocalDate.now(BILLING_ZONE).withDayOfMonth(1);
        // The conditional update serializes concurrent reservations, including across app instances.
        return jdbc.update("""
                UPDATE cloud_invocation_budget
                SET used_count = CASE WHEN usage_month = ? THEN used_count + 1 ELSE 1 END,
                    usage_month = ?
                WHERE singleton_id = 1 AND (
                    usage_month IS NULL OR usage_month < ? OR (usage_month = ? AND used_count < ?)
                )
                """, month, month, month, month, limit) == 1;
    }
}
