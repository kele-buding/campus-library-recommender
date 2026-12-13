package com.campus.library;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** A-W4-1：通过完整的会话、CSRF 和流通事务链路抢借最后一册。 */
@SpringBootTest(properties = "app.cloud.mock-mode=true")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
class RoleAWeek4AcceptanceTest {
    private static final int STUDENTS = 10;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SeedDatasetService seed;
    @Autowired
    @Qualifier("purchaseRefreshExecutor")
    private ThreadPoolTaskExecutor purchaseExecutor;

    private record Attempt(long studentId, ApiTestSession session, UUID requestId) {}
    private record Response(Attempt attempt, int status, JsonNode body) {}

    @AfterEach
    void drainPurchaseRefreshBeforeNextReset() {
        await().atMost(6, SECONDS).until(() -> purchaseExecutor.getActiveCount() == 0
                && purchaseExecutor.getThreadPoolExecutor().getQueue().isEmpty());
    }

    @RepeatedTest(3)
    void tenStudentsRaceForLastCopy(RepetitionInfo round) throws Exception {
        String password = UUID.randomUUID().toString();
        seed.seedDataset(true, password);
        assertThat(jdbc.queryForMap("SELECT available_count, version FROM book WHERE book_id = 115"))
                .containsEntry("available_count", 1).containsEntry("version", 1L);

        // 样例只有六名学生。补齐四个测试账号，提前登录，计时不含密码校验。
        for (int i = 7; i <= STUDENTS; i++) {
            jdbc.update("""
                    INSERT INTO account (login_name, password_hash, role, major_id, display_code)
                    SELECT ?, password_hash, role, major_id, ? FROM account WHERE login_name = 'a1'
                    """, "a" + i, "A" + i);
        }
        var start = new CyclicBarrier(STUDENTS);
        var tasks = new ArrayList<Callable<Response>>();
        for (int i = 1; i <= STUDENTS; i++) {
            Attempt attempt = login("a" + i, password);
            tasks.add(() -> {
                start.await(5, SECONDS);
                return checkout(attempt);
            });
        }

        var pool = Executors.newFixedThreadPool(STUDENTS);
        var successes = new ArrayList<Response>();
        long elapsedMs;
        try {
            long begin = System.nanoTime();
            var results = pool.invokeAll(tasks, 10, SECONDS);
            elapsedMs = (System.nanoTime() - begin) / 1_000_000;
            for (var result : results) {
                assertThat(result.isCancelled()).as("10 秒内全部完成抢借").isFalse();
                Response response = result.get();
                if (response.status() == 200) {
                    successes.add(response);
                } else {
                    assertThat(response.status()).as("借出失败响应 %s", response.body()).isEqualTo(409);
                    assertThat(response.body().required("error_code").asText()).isEqualTo("OUT_OF_STOCK");
                    assertThat(response.body().required("message").asText()).isEqualTo("当前无可借库存");
                    assertThat(response.body().required("request_id").asText())
                            .isEqualTo(response.attempt().requestId().toString());
                }
            }
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, SECONDS)).as("抢借线程已退出").isTrue();
        }

        assertThat(successes).hasSize(1);
        Response winner = successes.getFirst();
        assertThat(winner.body().required("book_id").asLong()).isEqualTo(115L);
        assertThat(winner.body().required("student_id").asLong()).isEqualTo(winner.attempt().studentId());
        assertThat(winner.body().required("available_count").asInt()).isZero();
        assertThat(winner.body().required("version").asLong()).isEqualTo(2L);
        assertSingleCheckout(winner);

        Response replay = checkout(winner.attempt());
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(winner.body());
        assertSingleCheckout(winner);
        System.out.printf("A-W4-1 round=%d book=115 students=%d OK=%d OUT_OF_STOCK=%d "
                        + "available=0 version=2 active=1 receipts=1 audits=1 replay=OK elapsed_ms=%d%n",
                round.getCurrentRepetition(), STUDENTS, successes.size(), STUDENTS - successes.size(), elapsedMs);
    }

    private Attempt login(String name, String password) throws Exception {
        var result = mvc.perform(post("/api/auth/login").with(ApiTestSession.csrf(mvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("loginName", name, "password", password))))
                .andExpect(status().isOk()).andReturn();
        JsonNode body = json.readTree(result.getResponse().getContentAsByteArray());
        var session = new ApiTestSession((MockHttpSession) result.getRequest().getSession(false),
                body.required("csrf_token").asText());
        return new Attempt(body.required("user_id").asLong(), session, UUID.randomUUID());
    }

    private Response checkout(Attempt attempt) throws Exception {
        var response = mvc.perform(post("/api/circulation/checkout").with(attempt.session().write())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("bookId", 115, "requestId", attempt.requestId()))))
                .andReturn().getResponse();
        return new Response(attempt, response.getStatus(), json.readTree(response.getContentAsByteArray()));
    }

    private void assertSingleCheckout(Response winner) {
        long student = winner.attempt().studentId();
        long loan = winner.body().required("loan_id").asLong();
        assertThat(jdbc.queryForMap("SELECT available_count, version FROM book WHERE book_id = 115"))
                .containsEntry("available_count", 0).containsEntry("version", 2L);
        assertThat(jdbc.queryForList("SELECT loan_id, student_id FROM loan WHERE book_id = 115 AND returned_on IS NULL"))
                .containsExactly(Map.of("loan_id", loan, "student_id", student));
        assertThat(jdbc.queryForList("SELECT actor_id, request_id FROM request_receipt WHERE operation = 'checkout'"))
                .containsExactly(Map.of("actor_id", student, "request_id", winner.attempt().requestId()));
        assertThat(jdbc.queryForList("SELECT actor_id, resource FROM audit_log WHERE action = 'checkout' AND outcome = 'success'"))
                .containsExactly(Map.of("actor_id", student, "resource", "loan:" + loan));
    }
}
