package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 回归测试（BUG-05）：关闭实验时钟开关后，借还业务必须使用真实日期而非 clock_setting.sim_date。
 */
@SpringBootTest(properties = "app.experimental-clock-enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ExperimentalClockOffTest {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    @Test
    void librarianCannotReadOrSetExperimentalClockWhenDisabled() throws Exception {
        MockHttpSession librarian = login("librarian");
        mockMvc.perform(get("/api/admin/clock").session(librarian))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error_code").value("EXPERIMENTAL_CLOCK_DISABLED"));
        mockMvc.perform(put("/api/admin/clock").with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sim_date\":\"2030-03-05\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error_code").value("EXPERIMENTAL_CLOCK_DISABLED"));
        mockMvc.perform(post("/api/admin/reminders/trigger").with(csrf(mockMvc, librarian)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error_code").value("EXPERIMENTAL_CLOCK_DISABLED"));
    }

    @Test
    void checkoutUsesRealDateWhenExperimentalClockIsDisabled() throws Exception {
        MockHttpSession a4Session = login("a4");
        LocalDate realToday = LocalDate.now(SHANGHAI_ZONE);
        mockMvc.perform(post("/api/circulation/checkout")
                        .with(csrf(mockMvc, a4Session))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "bookId", 115,
                                "requestId", UUID.randomUUID().toString()
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.borrowed_on").value(realToday.toString()))
                .andExpect(jsonPath("$.due_on").value(realToday.plusDays(14).toString()));
    }

    private MockHttpSession login(String loginName) throws Exception {
        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "loginName", loginName,
                                "password", "CampusLib#2026"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) loginResult.getRequest().getSession(false);
    }
}
