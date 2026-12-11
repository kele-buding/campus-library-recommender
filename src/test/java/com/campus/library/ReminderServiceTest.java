package com.campus.library;

import static org.assertj.core.api.Assertions.assertThat;

import com.campus.library.entity.Reminder;
import com.campus.library.mapper.ReminderMapper;
import com.campus.library.service.ReminderService;
import com.campus.library.service.SeedDatasetService;
import com.campus.library.config.AppProperties;
import com.campus.library.service.CloudQuotaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import java.time.YearMonth;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReminderServiceTest {

    @Autowired private ReminderService reminderService;
    @Autowired private ReminderMapper reminderMapper;
    @Autowired private SeedDatasetService seedDatasetService;
    @Autowired private AppProperties appProperties;
    @Autowired private CloudQuotaService cloudQuotaService;
    @Autowired private MockMvc mockMvc;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
        appProperties.getReminder().setCallbackSecret("test-secret");

        ReflectionTestUtils.setField(cloudQuotaService, "monthlyRequests", 0);
        ReflectionTestUtils.setField(cloudQuotaService, "budgetMonth", YearMonth.now());
    }

    @Test
    void reminderDateBoundariesMustBeCorrect() {

        int created = reminderService.generateOverdueReminders();

        // -1、0、+3 天应当生成提醒
        assertThat(created).isEqualTo(3);

        assertThat(reminderMapper.selectById(9L)).isNotNull();
        assertThat(reminderMapper.selectById(10L)).isNotNull();
        assertThat(reminderMapper.selectById(2L)).isNotNull();

        // +4 天不应生成提醒
        assertThat(reminderMapper.selectById(5L)).isNull();
    }

    @Test
    void repeatedExecutionMustNotCreateDuplicateReminders() {

        int firstCreated = reminderService.generateOverdueReminders();
        int secondCreated = reminderService.generateOverdueReminders();

        assertThat(firstCreated).isEqualTo(3);
        assertThat(secondCreated).isEqualTo(3);

        assertThat(reminderMapper.selectList(null)).hasSize(3);
    }

    @Test
    void exhaustedCloudQuotaMustBlockReminderCandidates() throws Exception {
        int limit = appProperties.getCloud().getMonthlyBudgetLimit();

        // 先消耗完本月额度
        for (int i = 0; i < limit; i++) {
            assertThat(cloudQuotaService.tryConsume()).isTrue();
        }

        // 确认额度已经耗尽
        assertThat(cloudQuotaService.getStatus().exhausted()).isTrue();

        // 再次请求提醒候选接口，应返回 HTTP 429
        mockMvc.perform(
                post("/api/reminders/overdue/candidates")
                        .header("X-Reminder-Token", "test-secret")
        ).andExpect(status().isTooManyRequests());
    }
}