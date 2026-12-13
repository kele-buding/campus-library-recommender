package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.entity.Reminder;
import com.campus.library.mapper.ReminderMapper;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {"app.cloud.callback-token=test-reminder-token", "app.cloud.mock-mode=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReminderAcceptanceTest {

    private static final String CANDIDATES = "/api/internal/reminders/candidates";
    private static final String APPLY_MARKS = "/api/internal/reminders/marks";
    private static final String TRIGGER = "/api/admin/reminders/trigger";
    private static final String CALLBACK_HEADER = "X-Reminder-Token";
    private static final String CALLBACK_TOKEN = "test-reminder-token";
    private static final String SEED_DATE = "2026-11-20";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper json;
    @Autowired private ReminderMapper reminderMapper;
    @Autowired private SeedDatasetService seed;

    @BeforeEach
    void resetDataset() {
        seed.seedDataset(true);
    }

    @Test
    void rem01ShowsDateBoundariesAndRecomputesWhenTheRealClockIsRestored() throws Exception {
        assertLoanStatus(login("a1"), 2, 3, true);
        assertLoanStatus(login("a2"), 5, 4, false);
        assertLoanStatus(login("a3"), 9, -1, true);
        assertLoanStatus(login("a4"), 10, 0, true);

        MockHttpSession librarian = login("librarian");
        LocalDate restored = LocalDate.parse(body(changeClock(librarian, "{\"sim_date\":null}")
                .andExpect(status().isOk())).path("today").asText());
        long daysUntilDue = ChronoUnit.DAYS.between(restored, LocalDate.of(2026, 11, 23));
        assertLoanStatus(login("a1"), 2, daysUntilDue, daysUntilDue <= 3);
    }

    @Test
    void rem02TimerAndManualRequestsConfirmTheSameMarksWithoutDuplicates() throws Exception {
        JsonNode candidates = body(mockMvc.perform(get(CANDIDATES).param("source", "timer")
                        .header(CALLBACK_HEADER, CALLBACK_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value(SEED_DATE))
                .andExpect(jsonPath("$.clock_version").value(1))
                .andExpect(jsonPath("$.candidates.length()").value(4))
                .andExpect(jsonPath("$.candidates[0].loan_id").value(2))
                .andExpect(jsonPath("$.candidates[0].due_on").value("2026-11-23")));
        assertThat(candidates.path("candidates").get(0).size()).isEqualTo(2);

        String marks = marks(SEED_DATE, 1, List.of(10L, 2L, 9L, 2L, 5L, 9999L));
        apply(marks).andExpect(status().isOk()).andExpect(jsonPath("$.accepted_count").value(3));
        mockMvc.perform(post(TRIGGER).with(csrf(mockMvc, login("librarian"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted_count").value(3));

        try (var executor = Executors.newFixedThreadPool(2)) {
            CountDownLatch start = new CountDownLatch(1);
            var first = executor.submit(() -> { start.await(); return httpStatus(apply(marks)); });
            var second = executor.submit(() -> { start.await(); return httpStatus(apply(marks)); });
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(200);
        }
        assertThat(reminderMapper.selectList(null)).extracting(Reminder::getLoanId)
                .containsExactlyInAnyOrder(2L, 9L, 10L);
        assertThat(reminderMapper.selectById(9L).getMarkedOn()).isEqualTo(LocalDate.parse(SEED_DATE));
        assertThat(reminderMapper.selectById(9L).getClockVersion()).isEqualTo(1L);
    }

    @Test
    void rem03RefusesStaleClockAndSkipsLoansReturnedAfterCandidateRead() throws Exception {
        apply(marks(SEED_DATE, 1, List.of(9L, 10L)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted_count").value(2));
        changeClock(login("librarian"), "{\"sim_date\":\"2026-11-19\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.clock_version").value(2));
        apply(marks(SEED_DATE, 1, List.of(9L, 10L)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error_code").value("STALE_CLOCK"));
        apply(marks(SEED_DATE, 2, List.of(9L, 10L)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error_code").value("STALE_CLOCK"));

        mockMvc.perform(get(CANDIDATES).param("source", "manual").header(CALLBACK_HEADER, CALLBACK_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.today").value("2026-11-19"));
        MockHttpSession student = login("a3");
        mockMvc.perform(post("/api/circulation/checkin").with(csrf(mockMvc, student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("loanId", 9, "requestId", UUID.randomUUID()))))
                .andExpect(status().isOk());
        apply(marks("2026-11-19", 2, List.of(9L, 10L)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted_count").value(1));
        assertThat(reminderMapper.selectById(9L).getClockVersion()).isEqualTo(1L);
        assertThat(reminderMapper.selectById(10L).getClockVersion()).isEqualTo(2L);
        assertThat(reminderMapper.selectById(10L).getMarkedOn()).isEqualTo(LocalDate.of(2026, 11, 19));
        JsonNode returned = readLoan(student, 9);
        assertThat(returned.path("highlight").asBoolean()).isFalse();
        assertThat(returned.path("days_until_due").isNull()).isTrue();
    }

    @Test
    void callbacksRequireTheServiceTokenAndManualTriggerRequiresLibrarianAndCsrf() throws Exception {
        MockHttpSession student = login("a1");
        mockMvc.perform(get(CANDIDATES)).andExpect(status().isForbidden());
        mockMvc.perform(get(CANDIDATES).header(CALLBACK_HEADER, "wrong")).andExpect(status().isForbidden());
        mockMvc.perform(post(APPLY_MARKS).with(csrf(mockMvc, student)).contentType(MediaType.APPLICATION_JSON)
                        .content(marks(SEED_DATE, 1, List.of(2L))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error_code").value("SERVICE_AUTH_INVALID"));
        mockMvc.perform(post(TRIGGER)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(TRIGGER).with(csrf(mockMvc, student))).andExpect(status().isForbidden());
        mockMvc.perform(post(TRIGGER).session(login("librarian")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error_code").value("CSRF_INVALID"));
        apply(marks(SEED_DATE, 1, List.of(0L, 2L))).andExpect(status().isBadRequest());
        assertThat(reminderMapper.selectCount(null)).isZero();
    }

    private MockHttpSession login(String loginName) throws Exception {
        return (MockHttpSession) mockMvc.perform(post("/api/auth/login").with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("loginName", loginName, "password", "CampusLib#2026"))))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private ResultActions changeClock(MockHttpSession librarian, String content) throws Exception {
        return mockMvc.perform(put("/api/admin/clock").with(csrf(mockMvc, librarian))
                .contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private String marks(String today, long clockVersion, List<Long> loanIds) throws Exception {
        return json.writeValueAsString(Map.of("today", today, "clock_version", clockVersion, "due_loan_ids", loanIds));
    }

    private ResultActions apply(String marks) throws Exception {
        return mockMvc.perform(post(APPLY_MARKS).header(CALLBACK_HEADER, CALLBACK_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(marks));
    }

    private void assertLoanStatus(MockHttpSession student, long loanId, long days, boolean highlighted) throws Exception {
        JsonNode loan = readLoan(student, loanId);
        assertThat(loan.path("days_until_due").asLong()).isEqualTo(days);
        assertThat(loan.path("highlight").asBoolean()).isEqualTo(highlighted);
    }

    private JsonNode readLoan(MockHttpSession student, long loanId) throws Exception {
        JsonNode records = body(mockMvc.perform(get("/api/circulation/loans").session(student)).andExpect(status().isOk()));
        for (JsonNode record : records) {
            if (record.path("loan_id").asLong() == loanId) {
                return record;
            }
        }
        throw new AssertionError("Loan missing from student record: " + loanId);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private int httpStatus(ResultActions result) {
        return result.andReturn().getResponse().getStatus();
    }
}
