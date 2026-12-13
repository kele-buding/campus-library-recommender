package com.campus.library.controller;

import com.campus.library.config.AppProperties;
import com.campus.library.entity.ClockSetting;
import com.campus.library.entity.DatasetSeedState;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.ClockSettingMapper;
import com.campus.library.mapper.DatasetSeedStateMapper;
import com.campus.library.service.CloudInvocationBudget;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DU-10 运维诊断接口（health_check）。
 */
@RestController
public class HealthController {

    private final BookMapper bookMapper;
    private final ClockSettingMapper clockSettingMapper;
    private final DatasetSeedStateMapper datasetSeedStateMapper;
    private final AppProperties appProperties;
    private final CloudInvocationBudget budget;

    public HealthController(
            BookMapper bookMapper,
            ClockSettingMapper clockSettingMapper,
            DatasetSeedStateMapper datasetSeedStateMapper,
            AppProperties appProperties,
            CloudInvocationBudget budget
    ) {
        this.bookMapper = bookMapper;
        this.clockSettingMapper = clockSettingMapper;
        this.datasetSeedStateMapper = datasetSeedStateMapper;
        this.appProperties = appProperties;
        this.budget = budget;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        CloudInvocationBudget.QuotaStatus quota;
        DatasetSeedState seedState;
        ClockSetting clock;
        long bookCount;
        try {
            seedState = datasetSeedStateMapper.selectById((short) 1);
            clock = clockSettingMapper.selectById((short) 1);
            bookCount = bookMapper.selectCount(null);
            quota = budget.getStatus();
        } catch (Exception ex) {
            // 诊断接口不向匿名请求暴露数据库连接信息。
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "status", "degraded", "database", Map.of("ok", false, "error", "数据库连接暂不可用")));
        }

        Map<String, Object> dbInfo = new LinkedHashMap<>();
        dbInfo.put("ok", true);
        dbInfo.put("error", null);

        Map<String, Object> datasetInfo = new LinkedHashMap<>();
        datasetInfo.put("seeded", seedState != null);
        datasetInfo.put("version", seedState != null ? seedState.getDatasetVersion() : null);
        datasetInfo.put("book_count", bookCount);

        Map<String, Object> clockInfo = new LinkedHashMap<>();
        clockInfo.put("experimental_enabled", appProperties.isExperimentalClockEnabled());
        clockInfo.put("sim_date", clock != null && clock.getSimDate() != null ? clock.getSimDate().toString() : null);
        clockInfo.put("clock_version", clock != null ? clock.getClockVersion() : null);

        Map<String, Object> cloudInfo = new LinkedHashMap<>();
        cloudInfo.put("mock_mode", appProperties.getCloud().isMockMode());
        cloudInfo.put("region", appProperties.getCloud().getRegion());

        cloudInfo.put("monthly_limit", quota.monthlyLimit());
        cloudInfo.put("used", quota.used());
        cloudInfo.put("remaining", quota.remaining());
        cloudInfo.put("exhausted", quota.exhausted());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ok");
        body.put("database", dbInfo);
        body.put("dataset", datasetInfo);
        body.put("clock", clockInfo);
        body.put("cloud", cloudInfo);

        return ResponseEntity.ok(body);
    }
}
