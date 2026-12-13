package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.web.servlet.MvcResult;

/**
 * 角色 C / C-W4-1：统计查询索引与本地 P95 验收。
 *
 * 覆盖馆藏、借阅榜、专业推荐、相似推荐四条角色 C 查询路径；
 * 在本机 H2 兼容模式验证 P95，真实 PostgreSQL 16 需在目标环境复跑。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoleCWeek4PerformanceTest {

    private static final int WARMUP = 3;
    private static final int ROUNDS = 20;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    @Test
    void roleCQueriesP95UnderTwoSecondsAndIndexesExist() throws Exception {
        MockHttpSession student = login("a1");
        MockHttpSession librarian = login("librarian");

        long catalogP95 = measure("/api/books?page=1&size=50", student);
        long rankingP95 = measure("/api/analysis/ranking", librarian);
        long majorP95 = measure("/api/analysis/major-recommendation", student);
        long similarP95 = measure("/api/recommendations/similar", student);

        System.out.println("role C P95(ms): catalog=" + catalogP95
                + ", ranking=" + rankingP95
                + ", major=" + majorP95
                + ", similar=" + similarP95);

        assertThat(catalogP95).isLessThan(2000L);
        assertThat(rankingP95).isLessThan(2000L);
        assertThat(majorP95).isLessThan(2000L);
        assertThat(similarP95).isLessThan(2000L);

        try (var connection = jdbcTemplate.getDataSource().getConnection()) {
            assertThat(hasIndex(connection, "loan", "idx_loan_student_id")).isTrue();
            assertThat(hasIndex(connection, "reservation", "idx_reservation_student_id")).isTrue();
        }
    }

    private boolean hasIndex(Connection connection, String table, String name) throws SQLException {
        try (var indexes = connection.getMetaData().getIndexInfo(null, connection.getSchema(), table, false, false)) {
            while (indexes.next()) {
                if (name.equalsIgnoreCase(indexes.getString("INDEX_NAME"))) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * C-W4-1 明确要求“本地常用查询在 10 并发下 P95 ≤ 2 秒”；
     * 这里用 10 个线程并发跑四条角色 C 查询，各采样 30 次。
     */
    @Test
    void tenConcurrentRoleCQueriesP95UnderTwoSeconds() throws Exception {
        MockHttpSession student = login("a1");
        MockHttpSession librarian = login("librarian");

        // 预热
        measureOnce("/api/books?page=1&size=50", student);
        measureOnce("/api/analysis/ranking", librarian);
        measureOnce("/api/analysis/major-recommendation", student);
        measureOnce("/api/recommendations/similar", student);

        List<Long> catalog = Collections.synchronizedList(new ArrayList<>());
        List<Long> ranking = Collections.synchronizedList(new ArrayList<>());
        List<Long> major = Collections.synchronizedList(new ArrayList<>());
        List<Long> similar = Collections.synchronizedList(new ArrayList<>());

        int threads = 10;
        int rounds = 3;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    for (int round = 0; round < rounds; round++) {
                        catalog.add(measureOnce("/api/books?page=1&size=50", student));
                        ranking.add(measureOnce("/api/analysis/ranking", librarian));
                        major.add(measureOnce("/api/analysis/major-recommendation", student));
                        similar.add(measureOnce("/api/recommendations/similar", student));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        long catalogP95 = p95(catalog);
        long rankingP95 = p95(ranking);
        long majorP95 = p95(major);
        long similarP95 = p95(similar);
        System.out.println("role C 10-concurrent P95(ms): catalog=" + catalogP95
                + ", ranking=" + rankingP95
                + ", major=" + majorP95
                + ", similar=" + similarP95);

        assertThat(catalogP95).isLessThan(2000L);
        assertThat(rankingP95).isLessThan(2000L);
        assertThat(majorP95).isLessThan(2000L);
        assertThat(similarP95).isLessThan(2000L);
    }

    private long measureOnce(String path, MockHttpSession session) throws Exception {
        long start = System.nanoTime();
        mockMvc.perform(get(path).session(session)).andExpect(status().isOk());
        return (System.nanoTime() - start) / 1_000_000;
    }

    private long p95(List<Long> durations) {
        List<Long> copy;
        synchronized (durations) {
            copy = new ArrayList<>(durations);
        }
        copy.sort(Long::compareTo);
        return copy.get((int) Math.ceil(0.95 * copy.size()) - 1);
    }

    private long measure(String path, MockHttpSession session) throws Exception {
        for (int i = 0; i < WARMUP; i++) {
            mockMvc.perform(get(path).session(session)).andExpect(status().isOk());
        }
        List<Long> durations = new ArrayList<>();
        for (int i = 0; i < ROUNDS; i++) {
            long start = System.nanoTime();
            mockMvc.perform(get(path).session(session)).andExpect(status().isOk());
            durations.add((System.nanoTime() - start) / 1_000_000);
        }
        durations.sort(Long::compareTo);
        return durations.get((int) Math.ceil(0.95 * ROUNDS) - 1);
    }

    private MockHttpSession login(String loginName) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "loginName", loginName,
                                "password", "CampusLib#2026"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }
}
