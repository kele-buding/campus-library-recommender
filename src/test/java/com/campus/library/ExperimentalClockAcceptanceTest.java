package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.mapper.ClockSettingMapper;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneId;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ExperimentalClockAcceptanceTest {

    private static final String CLOCK_URL = "/api/admin/clock";
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;
    @Autowired
    private ClockSettingMapper clockSettingMapper;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    @Test
    void onlyLibrarianMayReadOrSetExperimentalClock() throws Exception {
        mockMvc.perform(get(CLOCK_URL)).andExpect(status().isUnauthorized());
        mockMvc.perform(put(CLOCK_URL)
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sim_date\":null}"))
                .andExpect(status().isUnauthorized());

        for (String loginName : List.of("a4", "buyer", "sysadmin")) {
            MockHttpSession session = login(loginName);
            mockMvc.perform(get(CLOCK_URL).session(session))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error_code").value("FORBIDDEN"));
            putClock(session, "{\"sim_date\":null}")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error_code").value("FORBIDDEN"));
        }

        mockMvc.perform(get(CLOCK_URL).session(login("librarian")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value("2026-11-20"))
                .andExpect(jsonPath("$.clock_version").value(1));
    }

    @Test
    void setAndRestoreAdvanceVersionAndPersistEffectiveDate() throws Exception {
        MockHttpSession librarian = login("librarian");
        putDate(librarian, "2030-03-05")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value("2030-03-05"))
                .andExpect(jsonPath("$.clock_version").value(2));
        mockMvc.perform(get(CLOCK_URL).session(librarian))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value("2030-03-05"))
                .andExpect(jsonPath("$.clock_version").value(2));

        LocalDate beforeRestore = LocalDate.now(SHANGHAI_ZONE);
        JsonNode restored = responseBody(putClock(librarian, "{\"sim_date\":null}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clock_version").value(3)));
        assertThat(restored.path("today").asText())
                .isIn(beforeRestore.toString(), LocalDate.now(SHANGHAI_ZONE).toString());
        assertThat(clockSettingMapper.selectById((short) 1).getSimDate()).isNull();
        mockMvc.perform(get(CLOCK_URL).session(librarian))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clock_version").value(3));
    }

    @Test
    void invalidDatePayloadLeavesClockUnchanged() throws Exception {
        MockHttpSession librarian = login("librarian");
        for (String payload : List.of("{}", "{\"sim_date\":\"2030-02-30\"}",
                "{\"sim_date\":\"2030-3-5\"}", "{\"sim_date\":[2030,3,5]}")) {
            putClock(librarian, payload).andExpect(status().isBadRequest());
        }

        mockMvc.perform(get(CLOCK_URL).session(librarian))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value("2026-11-20"))
                .andExpect(jsonPath("$.clock_version").value(1));
    }

    @Test
    void circulationUsesDateChangedThroughClockEndpoint() throws Exception {
        MockHttpSession librarian = login("librarian");
        MockHttpSession student = login("a4");
        putDate(librarian, "2030-03-05").andExpect(status().isOk());

        JsonNode checkout = responseBody(mockMvc.perform(post("/api/circulation/checkout")
                        .with(csrf(mockMvc, student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "bookId", 115, "requestId", UUID.randomUUID().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.borrowed_on").value("2030-03-05"))
                .andExpect(jsonPath("$.due_on").value("2030-03-19")));
        long loanId = checkout.path("loan_id").asLong();

        putDate(librarian, "2030-03-04").andExpect(status().isOk());
        checkin(student, loanId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error_code").value("CLOCK_BEFORE_BORROW_DATE"));

        putDate(librarian, "2030-03-06").andExpect(status().isOk());
        checkin(student, loanId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.returned_on").value("2030-03-06"))
                .andExpect(jsonPath("$.available_count").value(1));
    }

    @Test
    void concurrentFirstWritesInitializeClockWithoutLosingVersionIncrements() throws Exception {
        clockSettingMapper.deleteById((short) 1);
        MockHttpSession firstLibrarian = login("librarian");
        MockHttpSession secondLibrarian = login("librarian");
        LocalDate beforeRead = LocalDate.now(SHANGHAI_ZONE);
        JsonNode uninitialized = responseBody(mockMvc.perform(get(CLOCK_URL).session(firstLibrarian))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clock_version").value(1)));
        assertThat(uninitialized.path("today").asText())
                .isIn(beforeRead.toString(), LocalDate.now(SHANGHAI_ZONE).toString());

        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> setAfterStart(ready, start, firstLibrarian, "2030-03-05"));
            var second = pool.submit(() -> setAfterStart(ready, start, secondLibrarian, "2030-03-06"));
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            long firstVersion = first.get(15, TimeUnit.SECONDS);
            long secondVersion = second.get(15, TimeUnit.SECONDS);
            assertThat(List.of(firstVersion, secondVersion)).containsExactlyInAnyOrder(2L, 3L);
            mockMvc.perform(get(CLOCK_URL).session(firstLibrarian))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.today").value(firstVersion == 3L ? "2030-03-05" : "2030-03-06"))
                    .andExpect(jsonPath("$.clock_version").value(3));
        } finally {
            pool.shutdownNow();
        }
    }

    private long setAfterStart(
            CountDownLatch ready, CountDownLatch start, MockHttpSession session, String date
    ) throws Exception {
        ready.countDown();
        assertThat(start.await(15, TimeUnit.SECONDS)).isTrue();
        return responseBody(putDate(session, date)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value(date)))
                .path("clock_version").asLong();
    }

    private ResultActions checkin(MockHttpSession session, long loanId) throws Exception {
        return mockMvc.perform(post("/api/circulation/checkin")
                .with(csrf(mockMvc, session))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "loanId", loanId, "requestId", UUID.randomUUID().toString()))));
    }

    private ResultActions putDate(MockHttpSession session, String date) throws Exception {
        return putClock(session, objectMapper.writeValueAsString(Map.of("sim_date", date)));
    }

    private ResultActions putClock(MockHttpSession session, String payload) throws Exception {
        return mockMvc.perform(put(CLOCK_URL).with(csrf(mockMvc, session))
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload));
    }

    private JsonNode responseBody(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private MockHttpSession login(String loginName) throws Exception {
        return (MockHttpSession) mockMvc.perform(post("/api/auth/login")
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "loginName", loginName, "password", "CampusLib#2026"))))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }
}
