package com.campus.library;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.entity.Reminder;
import com.campus.library.mapper.ReminderMapper;
import com.campus.library.service.ReminderService;
import com.campus.library.service.SeedDatasetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "test.database-name=reminder_quota",
        "app.cloud.callback-token=test-reminder-token",
        "app.cloud.monthly-budget-limit=1",
        "app.cloud.mock-mode=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReminderServiceTest {

    private static final String CANDIDATES = "/api/internal/reminders/candidates";
    @Autowired private ReminderService reminders;
    @Autowired private ReminderMapper marks;
    @Autowired private SeedDatasetService seed;
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void resetDataset() {
        seed.seedDataset(true);
        jdbc.update("UPDATE cloud_invocation_budget SET usage_month = NULL, used_count = 0 WHERE singleton_id = 1");
    }

    @Test
    void repeatedManualTriggersMarkOnlyOverdueTodayAndThreeDayLoans() {
        for (int run = 0; run < 2; run++) {
            assertThat(reminders.triggerManual().acceptedCount()).isEqualTo(3);
            assertThat(marks.selectList(null)).extracting(Reminder::getLoanId)
                    .containsExactlyInAnyOrder(2L, 9L, 10L);
        }
    }

    @Test
    void exhaustedQuotaBlocksTimerButDoesNotDoubleChargeManualCallbacks() throws Exception {
        mvc.perform(get(CANDIDATES).param("source", "timer").header("X-Reminder-Token", "test-reminder-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates.length()").value(4));
        mvc.perform(get(CANDIDATES).param("source", "timer").header("X-Reminder-Token", "test-reminder-token"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error_code").value("CLOUD_BUDGET_EXHAUSTED"));
        // 手工触发在调用 FunctionGraph 前计费，回调取候选时不能再次扣减。
        mvc.perform(get(CANDIDATES).param("source", "manual").header("X-Reminder-Token", "test-reminder-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates.length()").value(4));
        assertThat(marks.selectCount(null)).isZero();
    }
}
