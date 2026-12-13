package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.library.entity.Account;
import com.campus.library.entity.AuditLog;
import com.campus.library.mapper.AccountMapper;
import com.campus.library.mapper.AuditLogMapper;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.LoanMapper;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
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
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LibrarianCirculationAcceptanceTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;
    @Autowired
    private AccountMapper accountMapper;
    @Autowired
    private AuditLogMapper auditLogMapper;
    @Autowired
    private BookMapper bookMapper;
    @Autowired
    private LoanMapper loanMapper;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    @Test
    void proxyStudentOptionsArePrivateAndIncludeDisabledBorrowersUntilTheirLastReturn() throws Exception {
        Account inactive = account("a6");
        inactive.setIsActive(false);
        accountMapper.updateById(inactive);
        Account inactiveBorrower = account("a1");
        inactiveBorrower.setIsActive(false);
        accountMapper.updateById(inactiveBorrower);

        mockMvc.perform(get("/api/circulation/students")).andExpect(status().isUnauthorized());
        for (String loginName : List.of("a4", "buyer", "sysadmin")) {
            mockMvc.perform(get("/api/circulation/students").session(login(loginName)))
                    .andExpect(status().isForbidden());
        }

        MockHttpSession librarian = login("librarian");
        JsonNode options = response(mockMvc.perform(get("/api/circulation/students").session(librarian))
                .andExpect(status().isOk()));
        assertThat(options).hasSize(5).allSatisfy(option -> {
            assertThat(option.size()).isEqualTo(3);
            assertThat(option.hasNonNull("student_id")).isTrue();
            assertThat(option.hasNonNull("display_code")).isTrue();
            assertThat(option.path("student_id").asLong()).isNotEqualTo(inactive.getUserId());
            assertThat(option.get("borrow_allowed").booleanValue())
                    .isEqualTo(option.path("student_id").asLong() != inactiveBorrower.getUserId());
        });
        performPost(librarian, "/api/circulation/checkout", Map.of(
                "bookId", 115L, "studentId", inactiveBorrower.getUserId(), "requestId", UUID.randomUUID()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error_code").value("INVALID_STUDENT"));
        performPost(librarian, "/api/circulation/checkin", Map.of("loanId", 2L, "requestId", UUID.randomUUID()))
                .andExpect(status().isOk());
        JsonNode refreshed = response(mockMvc.perform(get("/api/circulation/students").session(librarian))
                .andExpect(status().isOk()));
        assertThat(refreshed).hasSize(4).allSatisfy(option ->
                assertThat(option.path("student_id").asLong()).isNotEqualTo(inactiveBorrower.getUserId()));
    }

    @Test
    void librarianCanProxyLoanUsingClockAndEachSuccessfulWriteAuditsOnce() throws Exception {
        long actorId = account("librarian").getUserId();
        long studentId = account("a4").getUserId();
        MockHttpSession librarian = login("librarian");
        setClock(librarian, "2030-03-05");

        Map<String, Object> checkout = Map.of("bookId", 115L, "studentId", studentId, "requestId", UUID.randomUUID());
        long loanId = response(performPost(librarian, "/api/circulation/checkout", checkout)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.student_id").value(studentId))
                .andExpect(jsonPath("$.borrowed_on").value("2030-03-05"))
                .andExpect(jsonPath("$.available_count").value(0)))
                .path("loan_id").asLong();
        performPost(librarian, "/api/circulation/checkout", checkout)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.loan_id").value(loanId));
        assertThat(successfulAudits("checkout", loanId)).singleElement()
                .satisfies(audit -> assertThat(audit.getActorId()).isEqualTo(actorId));

        Map<String, Object> checkin = Map.of("loanId", loanId, "requestId", UUID.randomUUID());
        setClock(librarian, "2030-03-04");
        performPost(librarian, "/api/circulation/checkin", checkin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error_code").value("CLOCK_BEFORE_BORROW_DATE"));
        assertThat(loanMapper.selectById(loanId).getReturnedOn()).isNull();
        assertThat(bookMapper.selectById(115L).getAvailableCount()).isZero();
        assertThat(successfulAudits("checkin", loanId)).isEmpty();

        setClock(librarian, "2030-03-05");
        for (int attempt = 0; attempt < 2; attempt++) {
            performPost(librarian, "/api/circulation/checkin", checkin)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.returned_on").value("2030-03-05"))
                    .andExpect(jsonPath("$.available_count").value(1));
        }
        assertThat(loanMapper.selectById(loanId).getReturnedOn()).isEqualTo(LocalDate.of(2030, 3, 5));
        assertThat(bookMapper.selectById(115L).getAvailableCount()).isEqualTo(1);
        assertThat(successfulAudits("checkin", loanId)).singleElement()
                .satisfies(audit -> assertThat(audit.getActorId()).isEqualTo(actorId));
    }

    private Account account(String loginName) {
        return accountMapper.selectOne(Wrappers.<Account>lambdaQuery().eq(Account::getLoginName, loginName));
    }

    private List<AuditLog> successfulAudits(String action, long loanId) {
        return auditLogMapper.selectList(Wrappers.<AuditLog>lambdaQuery()
                .eq(AuditLog::getAction, action)
                .eq(AuditLog::getResource, "loan:" + loanId)
                .eq(AuditLog::getOutcome, "success"));
    }

    private MockHttpSession login(String loginName) throws Exception {
        return (MockHttpSession) performPost(null, "/api/auth/login", Map.of(
                "loginName", loginName, "password", "CampusLib#2026"))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private void setClock(MockHttpSession session, String date) throws Exception {
        mockMvc.perform(put("/api/admin/clock").with(csrf(mockMvc, session))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("sim_date", date))))
                .andExpect(status().isOk());
    }

    private ResultActions performPost(MockHttpSession session, String path, Map<String, Object> payload) throws Exception {
        return mockMvc.perform(post(path)
                .with(csrf(mockMvc, session))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload)));
    }

    private JsonNode response(ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString());
    }
}
