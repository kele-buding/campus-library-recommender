package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.service.CloudInvocationBudget;
import com.campus.library.service.SeedDatasetService;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "test.database-name=quota_test",
        "app.cloud.callback-token=dev-callback-token-change-me",
        "app.cloud.monthly-budget-limit=2"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PurchaseQuotaIntegrationTest {
    @Autowired private MockMvc mockMvc;
    @Autowired private CloudInvocationBudget budget;
    @Autowired private SeedDatasetService seed;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void resetBeforeEach() {
        seed.seedDataset(true);
        clearTestBudget();
    }

    @AfterEach
    void clearTestBudget() {
        jdbc.update("UPDATE cloud_invocation_budget SET usage_month = NULL, used_count = 0 WHERE singleton_id = 1");
    }

    @Test
    void previousTemplateTokenCannotAuthorizeACloudCallback() throws Exception {
        mockMvc.perform(get("/api/internal/reminders/candidates")
                        .header("X-Reminder-Token", "dev-callback-token-change-me"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error_code").value("SERVICE_AUTH_INVALID"));
        assertThat(budget.getStatus().used()).isZero();
    }

    @Test
    void exhaustedQuotaMustMakePurchaseEndpointUnavailable() throws Exception {
        assertThat(budget.reserve()).isTrue();
        assertThat(budget.reserve()).isTrue();
        assertThat(budget.reserve()).isFalse();

        var login = mockMvc.perform(post("/api/auth/login").with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"loginName":"buyer","password":"CampusLib#2026"}
                                """))
                .andExpect(status().isOk()).andReturn();
        var buyer = (MockHttpSession) login.getRequest().getSession(false);
        mockMvc.perform(get("/api/purchase/suggestions").session(buyer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("unavailable"))
                .andExpect(jsonPath("$.items[?(@.sync_state == 'pending_sync')]").isEmpty());
    }

    @Test
    void healthEndpointMustReportExhaustedQuota() throws Exception {
        assertThat(budget.reserve()).isTrue();
        assertThat(budget.reserve()).isTrue();
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cloud.monthly_limit").value(2))
                .andExpect(jsonPath("$.cloud.used").value(2))
                .andExpect(jsonPath("$.cloud.remaining").value(0))
                .andExpect(jsonPath("$.cloud.exhausted").value(true));
    }

    @Test
    void resettingDatasetMustNotResetCloudQuota() {
        assertThat(budget.reserve()).isTrue();
        assertThat(budget.reserve()).isTrue();
        seed.seedDataset(true);
        assertThat(budget.getStatus().used()).isEqualTo(2);
        assertThat(budget.reserve()).isFalse();
    }

    @Test
    void healthAndReservationUseTheSameBillingMonth() throws Exception {
        LocalDate month = LocalDate.now(ZoneId.of("Asia/Shanghai")).withDayOfMonth(1);
        jdbc.update("UPDATE cloud_invocation_budget SET usage_month = ?, used_count = 2 WHERE singleton_id = 1",
                month.minusMonths(1));
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cloud.used").value(0))
                .andExpect(jsonPath("$.cloud.remaining").value(2))
                .andExpect(jsonPath("$.cloud.exhausted").value(false));
        assertThat(budget.reserve()).isTrue();
        assertThat(budget.getStatus().used()).isEqualTo(1);
        jdbc.update("UPDATE cloud_invocation_budget SET usage_month = ? WHERE singleton_id = 1", month.plusMonths(1));
        assertThat(budget.getStatus().exhausted()).isTrue();
        assertThat(budget.reserve()).isFalse();
    }
}
