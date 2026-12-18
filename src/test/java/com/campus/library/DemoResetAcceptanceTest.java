package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.security.DemoResetGuard;
import com.campus.library.service.SeedDatasetService;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// 即使外部回归脚本指定 PostgreSQL，此处的清库测试也只使用独立的内存 H2。
@SpringBootTest(args = "--seed", properties = {
        "test.database-name=demo_reset",
        "spring.datasource.url=jdbc:h2:mem:${test.database-name};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.flyway.locations=classpath:db/migration/h2", "app.cloud.mock-mode=true",
        "app.cloud.obs.enabled=false", "app.experimental-clock-enabled=true", "server.address=127.0.0.1"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DemoResetAcceptanceTest {
    private static final String RESET = "/api/admin/demo/reset";
    private static final String CONFIRM = "{\"confirm\":true}";
    @Autowired private MockMvc mvc;
    @Autowired private DemoResetGuard guard;
    @Autowired private SeedDatasetService dataset;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;

    @Test
    void recoveryCanRollBackAndLeavesCloudBudgetAlone() {
        long librarian = jdbc.queryForObject("select user_id from account where login_name='librarian'", Long.class);
        jdbc.update("update book set title='回滚检查' where book_id=115");
        try {
            transactions.executeWithoutResult(tx -> {
                jdbc.update("update cloud_invocation_budget set used_count=42 where singleton_id=1");
                dataset.restoreDemoDataset(librarian);
                assertThat(jdbc.queryForObject("select title from book where book_id=115", String.class))
                        .isEqualTo("人工智能概论");
                assertThat(jdbc.queryForObject("select used_count from cloud_invocation_budget", Integer.class))
                        .isEqualTo(42);
                tx.setRollbackOnly();
            });
            assertThat(jdbc.queryForObject("select title from book where book_id=115", String.class))
                    .isEqualTo("回滚检查");
        } finally {
            jdbc.update("update book set title='人工智能概论' where book_id=115");
        }
    }

    @Test
    void rejectsUnmarkedDatabaseAndDiscardsStaleQueuedJobs() throws Exception {
        var librarian = login("librarian");
        jdbc.update("update dataset_seed_state set dataset_version='unknown'");
        try {
            mvc.perform(get(RESET).session(librarian)).andExpect(jsonPath("$.enabled").value(false));
            mvc.perform(reset(librarian)).andExpect(status().isForbidden());
        } finally {
            jdbc.update("update dataset_seed_state set dataset_version=?", SeedDatasetService.DATASET_VERSION);
        }
        AtomicBoolean ran = new AtomicBoolean();
        Runnable stale = guard.decorate(() -> ran.set(true));
        mvc.perform(reset(librarian)).andExpect(status().isOk());
        stale.run();
        assertThat(ran).isFalse();
        guard.decorate(() -> ran.set(true)).run();
        assertThat(ran).isTrue();
    }

    @Test
    void rejectsUnauthenticatedOtherRolesRemoteUnconfirmedAndForgedRequests() throws Exception {
        mvc.perform(post(RESET).contentType(APPLICATION_JSON).content(CONFIRM)).andExpect(status().isUnauthorized());
        for (String name : List.of("a1", "buyer", "sysadmin")) {
            mvc.perform(reset(login(name))).andExpect(status().isForbidden());
        }
        var librarian = login("librarian");
        mvc.perform(get(RESET).session(librarian))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true));
        mvc.perform(reset(librarian).with(request -> {
            request.setRemoteAddr("192.0.2.5");
            return request;
        })).andExpect(status().isForbidden());
        mvc.perform(post(RESET).session(librarian).contentType(APPLICATION_JSON).content(CONFIRM))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error_code").value("CSRF_INVALID"));
        mvc.perform(post(RESET).session(librarian).header(ApiTestSession.CSRF_HEADER, "forged")
                        .contentType(APPLICATION_JSON).content(CONFIRM))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error_code").value("CSRF_INVALID"));
        mvc.perform(reset(librarian).content("{\"confirm\":false}")).andExpect(status().isBadRequest());
    }

    @Test
    void restoresSharedDataTwiceWhilePreservingOnlySeededSessions() throws Exception {
        var student = login("a1");
        var librarian = login("librarian");
        var admin = login("sysadmin");
        mvc.perform(post("/api/circulation/checkin").with(csrf(mvc, student)).contentType(APPLICATION_JSON)
                        .content("{\"loanId\":2,\"requestId\":\"%s\"}".formatted(UUID.randomUUID())))
                .andExpect(status().isOk());
        mvc.perform(post("/api/circulation/checkout").with(csrf(mvc, student)).contentType(APPLICATION_JSON)
                        .content("{\"bookId\":115,\"requestId\":\"%s\"}".formatted(UUID.randomUUID())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_count").value(0));
        mvc.perform(put("/api/admin/clock").with(csrf(mvc, librarian)).contentType(APPLICATION_JSON)
                        .content("{\"sim_date\":\"2026-11-24\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.today").value("2026-11-24"));
        mvc.perform(post("/api/admin/accounts").with(csrf(mvc, admin)).contentType(APPLICATION_JSON)
                        .content("""
                                {"loginName":"other_staff","password":"CampusLib#2026","role":"librarian"}
                                """))
                .andExpect(status().isCreated());
        var extra = login("other_staff");
        mvc.perform(reset(extra)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/clock").session(librarian)).andExpect(jsonPath("$.today").value("2026-11-24"));

        for (int i = 0; i < 2; i++) {
            mvc.perform(reset(librarian))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("seeded"))
                    .andExpect(jsonPath("$.counts.accounts").value(9)).andExpect(jsonPath("$.counts.books").value(15))
                    .andExpect(jsonPath("$.counts.loans").value(17)).andExpect(jsonPath("$.counts.active_loans").value(4))
                    .andExpect(jsonPath("$.counts.active_reservations").value(3))
                    .andExpect(jsonPath("$.counts.assets").value(16))
                    .andExpect(jsonPath("$.checks.inventory_consistent").value(true))
                    .andExpect(jsonPath("$.checks.book_115_available").value(1));
            mvc.perform(get("/api/admin/clock").session(librarian)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.today").value("2026-11-20"));
            mvc.perform(get("/api/circulation/loans").session(student)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].book_id").value(102))
                    .andExpect(jsonPath("$[0].returned_on").doesNotExist());
        }
        mvc.perform(get("/api/auth/me").session(extra)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/accounts").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(9));
    }

    private MockHttpSession login(String name) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/auth/login").with(csrf(mvc, null)).contentType(APPLICATION_JSON)
                        .content("{\"loginName\":\"%s\",\"password\":\"CampusLib#2026\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private MockHttpServletRequestBuilder reset(MockHttpSession session) throws Exception {
        return post(RESET).with(csrf(mvc, session)).contentType(APPLICATION_JSON).content(CONFIRM);
    }
}
