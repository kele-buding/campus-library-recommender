package com.campus.library;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.config.AppProperties;
import com.campus.library.service.CloudQuotaService;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.YearMonth;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PurchaseQuotaIntegrationTest {

    private static final String DEFAULT_PWD = "CampusLib#2026";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AppProperties appProperties;

    @Autowired
    private CloudQuotaService cloudQuotaService;

    @Autowired
    private SeedDatasetService seedDatasetService;

    @BeforeEach
    void resetBeforeEach() {
        seedDatasetService.seedDataset(true);

        ReflectionTestUtils.setField(
                cloudQuotaService, "monthlyRequests", 0
        );

        ReflectionTestUtils.setField(
                cloudQuotaService, "budgetMonth", YearMonth.now()
        );
    }

    @Test
    void exhaustedQuotaMustMakePurchaseEndpointUnavailable() throws Exception {

        int limit = appProperties.getCloud().getMonthlyBudgetLimit();

        // 消耗完本月额度
        for (int i = 0; i < limit; i++) {
            assertThat(cloudQuotaService.tryConsume()).isTrue();
        }

        assertThat(cloudQuotaService.getStatus().exhausted()).isTrue();

        // 使用采购角色登录
        MockHttpSession buyerSession = login("buyer", DEFAULT_PWD);

        // 使用真实 PurchaseSuggestionService 请求采购建议接口
        mockMvc.perform(
                        get("/api/purchase/suggestions").session(buyerSession)
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("unavailable"));
    }

    private MockHttpSession login(String loginName, String password) throws Exception {
        MvcResult result = mockMvc.perform(
                        post("/api/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of(
                                        "loginName", loginName,
                                        "password", password
                                )))
                )
                .andExpect(status().isOk())
                .andReturn();

        return (MockHttpSession) result.getRequest().getSession(false);
    }

    @Test
    void healthEndpointMustReportExhaustedQuota() throws Exception {

        int limit = appProperties.getCloud().getMonthlyBudgetLimit();

        // 消耗完本月额度
        for (int i = 0; i < limit; i++) {
            assertThat(cloudQuotaService.tryConsume()).isTrue();
        }

        // 检查健康接口中的额度状态
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cloud.monthly_limit").value(limit))
                .andExpect(jsonPath("$.cloud.used").value(limit))
                .andExpect(jsonPath("$.cloud.remaining").value(0))
                .andExpect(jsonPath("$.cloud.exhausted").value(true));
    }
}