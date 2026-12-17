package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.library.entity.Account;
import com.campus.library.entity.Book;
import com.campus.library.mapper.AccountMapper;
import com.campus.library.mapper.BookMapper;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 角色 C 第 3 周验收测试：DU-08 相似推荐 + 推荐快照 / CSV 导出。
 *
 * 覆盖详细设计 13.3 的 SIM-01 ~ SIM-11 与 13.4 的 EXP-01 ~ EXP-03，
 * 另补充空结果、越权、快照不存在与 CSV 公式注入转义。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoleCWeek3AcceptanceTest {

    private static final String DEFAULT_PWD = "CampusLib#2026";
    private static final Instant QUERY_TIME = Instant.parse("2026-11-20T02:00:30Z");

    @MockitoBean
    private InstantSource timeSource;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;
    @Autowired
    private AccountMapper accountMapper;
    @Autowired
    private BookMapper bookMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetDataset() {
        when(timeSource.instant()).thenReturn(QUERY_TIME);
        seedDatasetService.seedDataset(true);
    }

    // =========================================================================
    // SIM-01 基例
    // =========================================================================

    @Test
    void sim01_baseCase() throws Exception {
        JsonNode items = query(login("a1"));

        assertOrder(items, 103, 105, 106);
        assertItem(items.get(0), 103, 2, 2, 1, "A2:101", "A3:102");
        assertItem(items.get(1), 105, 1, 1, 1, "A2:101");
        assertItem(items.get(2), 106, 2, 1, 1, "A3:102");
        assertThat(items.get(0).get("title").asText()).isEqualTo("数据库系统");
    }

    // =========================================================================
    // SIM-02 单本阈值：删除 L07 后 A3 与 A1 无交集
    // =========================================================================

    @Test
    void sim02_singleBookThreshold() throws Exception {
        jdbcTemplate.update("DELETE FROM loan WHERE loan_id = 7");

        JsonNode items = query(login("a1"));

        assertOrder(items, 103, 105);
        assertItem(items.get(0), 103, 2, 1, 1, "A2:101");
        assertItem(items.get(1), 105, 1, 1, 1, "A2:101");
    }

    // =========================================================================
    // SIM-03 零库存：A2、A3 分别新增 103 的在借记录
    // =========================================================================

    @Test
    void sim03_zeroStockCandidateRemoved() throws Exception {
        MockHttpSession a2 = login("a2");
        MockHttpSession a3 = login("a3");
        checkout(a2, 103);
        checkout(a3, 103);

        Book book103 = bookMapper.selectById(103L);
        assertThat(book103.getAvailableCount()).isZero();

        JsonNode items = query(login("a1"));
        assertOrder(items, 105, 106);
        assertItem(items.get(0), 105, 1, 1, 1, "A2:101");
        assertItem(items.get(1), 106, 2, 1, 1, "A3:102");
    }

    // =========================================================================
    // SIM-04 恢复可借：L05 归还后 104 回到候选
    // =========================================================================

    @Test
    void sim04_returnedLoanRestoresStock() throws Exception {
        checkin(login("librarian"), 5L);

        JsonNode items = query(login("a1"));
        assertOrder(items, 103, 104, 105, 106);
        assertItem(items.get(0), 103, 2, 2, 1, "A2:101", "A3:102");
        assertItem(items.get(1), 104, 1, 1, 1, "A2:101");
        assertItem(items.get(2), 105, 1, 1, 1, "A2:101");
        assertItem(items.get(3), 106, 2, 1, 1, "A3:102");
    }

    // =========================================================================
    // SIM-05 / SIM-06 无共同书、无历史
    // =========================================================================

    @Test
    void sim05_noCommonBooksReturnsEmpty() throws Exception {
        JsonNode items = query(login("a4"));
        assertThat(items.size()).isZero();
    }

    @Test
    void sim06_noHistoryReturnsEmpty() throws Exception {
        JsonNode items = query(login("a5"));
        assertThat(items.size()).isZero();
    }

    // =========================================================================
    // SIM-07 历史去重：重复借同一本不增加证据或共同书数
    // =========================================================================

    @Test
    void sim07_historyDeduplication() throws Exception {
        Account a2 = findAccount("a2");
        addHistoricalLoan(a2.getUserId(), 101L, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 8));
        addHistoricalLoan(a2.getUserId(), 103L, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 8));

        JsonNode items = query(login("a1"));
        assertOrder(items, 103, 105, 106);
        // 103 的 A2 证据只出现一次，共同书也只有 101
        assertItem(items.get(0), 103, 2, 2, 1, "A2:101", "A3:102");
    }

    // =========================================================================
    // SIM-08 自身排除：A2 查询不出现本人及本人借过的书
    // =========================================================================

    @Test
    void sim08_selfAndOwnHistoryExcluded() throws Exception {
        JsonNode items = query(login("a2"));

        assertOrder(items, 102, 106);
        assertItem(items.get(0), 102, 2, 2, 1, "A1:101", "A3:103");
        assertItem(items.get(1), 106, 2, 1, 1, "A3:103");
        // A2 借过的 101/103/104/105 均不得出现
        assertThat(ids(items)).doesNotContain(101L, 103L, 104L, 105L);
    }

    // =========================================================================
    // SIM-09 共同书数排序
    // =========================================================================

    @Test
    void sim09_maxOverlapOrdering() throws Exception {
        Account a2 = findAccount("a2");
        addHistoricalLoan(a2.getUserId(), 102L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2));
        addHistoricalLoan(a2.getUserId(), 109L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2));

        JsonNode items = query(login("a1"));

        assertOrder(items, 103, 105, 109, 106);
        assertItem(items.get(0), 103, 2, 2, 2, "A2:101,102", "A3:102");
        assertItem(items.get(1), 105, 1, 1, 2, "A2:101,102");
        assertItem(items.get(2), 109, 2, 1, 2, "A2:101,102");
        assertItem(items.get(3), 106, 2, 1, 1, "A3:102");
    }

    // =========================================================================
    // SIM-10 支持人数优先 + 最大共同书数次级排序
    // =========================================================================

    @Test
    void sim10_supportCountFirstThenOverlap() throws Exception {
        Account a4 = findAccount("a4");
        addHistoricalLoan(a4.getUserId(), 101L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3));
        addHistoricalLoan(a4.getUserId(), 102L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 3));

        JsonNode items = query(login("a1"));

        assertOrder(items, 103, 107, 108, 105, 106);
        assertItem(items.get(0), 103, 2, 2, 1, "A2:101", "A3:102");
        assertItem(items.get(1), 107, 1, 1, 2, "A4:101,102");
        assertItem(items.get(2), 108, 2, 1, 2, "A4:101,102");
        assertItem(items.get(3), 105, 1, 1, 1, "A2:101");
        assertItem(items.get(4), 106, 2, 1, 1, "A3:102");
    }

    // =========================================================================
    // SIM-11 已归还也属于本人历史
    // =========================================================================

    @Test
    void sim11_returnedBooksStillInOwnHistory() throws Exception {
        Account a1 = findAccount("a1");
        addHistoricalLoan(a1.getUserId(), 105L, LocalDate.of(2026, 11, 4), LocalDate.of(2026, 11, 5));

        JsonNode items = query(login("a1"));

        assertOrder(items, 103, 106);
        assertItem(items.get(0), 103, 2, 2, 2, "A2:101,105", "A3:102");
        assertItem(items.get(1), 106, 2, 1, 1, "A3:102");
        assertThat(ids(items)).doesNotContain(105L);
    }

    // =========================================================================
    // EXP-01 页面与导出文件一致
    // =========================================================================

    @Test
    void exp01_exportMatchesQuerySnapshot() throws Exception {
        MockHttpSession a1 = login("a1");
        JsonNode root = queryRoot(a1);
        String snapshotId = root.get("snapshot_id").asText();
        assertThat(UUID.fromString(snapshotId)).isNotNull();
        assertThat(root.get("expires_at").asText()).isNotBlank();

        MvcResult export = mockMvc.perform(get("/api/recommendations/similar/{id}/export", snapshotId)
                        .session(a1))
                .andExpect(status().isOk())
                .andReturn();

        String contentType = export.getResponse().getContentType();
        assertThat(contentType).contains("text/csv");
        String disposition = export.getResponse().getHeader("Content-Disposition");
        assertThat(disposition).contains("attachment").contains(snapshotId);

        byte[] bytes = export.getResponse().getContentAsByteArray();
        assertThat(bytes[0] & 0xFF).isEqualTo(0xEF);
        assertThat(bytes[1] & 0xFF).isEqualTo(0xBB);
        assertThat(bytes[2] & 0xFF).isEqualTo(0xBF);

        String csv = new String(bytes, StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFbook_id,title,available_count,support_count,max_overlap");
        String[] lines = csv.substring(1).split("\r\n");
        assertThat(lines).hasSize(4);

        assertThat(lines[1]).startsWith("103,数据库系统,2,2,1,");
        assertThat(lines[1]).contains("A2").contains("软件工程导论")
                .contains("A3").contains("离散数学");
        assertThat(lines[2]).startsWith("105,计算机网络,1,1,1,").contains("A2〔软件工程导论〕");
        assertThat(lines[3]).startsWith("106,信息检索,2,1,1,").contains("A3〔离散数学〕");
    }

    // =========================================================================
    // EXP-02 他人持快照 ID 导出被拒
    // =========================================================================

    @Test
    void exp02_otherStudentCannotExport() throws Exception {
        MockHttpSession a1 = login("a1");
        String snapshotId = queryRoot(a1).get("snapshot_id").asText();

        MvcResult denied = mockMvc.perform(get("/api/recommendations/similar/{id}/export", snapshotId)
                        .session(login("a2")))
                .andExpect(status().isForbidden())
                .andReturn();

        String body = denied.getResponse().getContentAsString();
        assertThat(body).contains("SNAPSHOT_FORBIDDEN");
        assertThat(body).doesNotContain("数据库系统");
        assertThat(denied.getResponse().getContentAsByteArray()).hasSizeLessThan(500);
    }

    // =========================================================================
    // EXP-03 快照过期后导出被拒
    // =========================================================================

    @Test
    void exp03_expiredSnapshotRejected() throws Exception {
        MockHttpSession a1 = login("a1");
        String snapshotId = queryRoot(a1).get("snapshot_id").asText();

        when(timeSource.instant()).thenReturn(QUERY_TIME.plusSeconds(11 * 60));
        mockMvc.perform(get("/api/recommendations/similar/{id}/export", snapshotId).session(a1))
                .andExpect(status().isGone());
    }

    @Test
    void exp03_snapshotExpiresAtExactlyTenMinutesAndRequeryRestoresExport() throws Exception {
        MockHttpSession a1 = login("a1");
        JsonNode first = queryRoot(a1);
        String id = first.get("snapshot_id").asText();
        assertThat(first.get("expires_at").asText()).isEqualTo("2026-11-20T10:10:30+08:00");

        Instant expiry = QUERY_TIME.plusSeconds(10 * 60);
        when(timeSource.instant()).thenReturn(expiry.minusNanos(1));
        mockMvc.perform(get("/api/recommendations/similar/{id}/export", id).session(a1))
                .andExpect(status().isOk());

        when(timeSource.instant()).thenReturn(expiry);
        mockMvc.perform(get("/api/recommendations/similar/{id}/export", id).session(login("a2")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error_code").value("SNAPSHOT_FORBIDDEN"));
        mockMvc.perform(get("/api/recommendations/similar/{id}/export", id).session(a1))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.error_code").value("SNAPSHOT_EXPIRED"));

        JsonNode refreshed = queryRoot(a1);
        String newId = refreshed.get("snapshot_id").asText();
        assertThat(newId).isNotEqualTo(id);
        assertThat(refreshed.get("expires_at").asText()).isEqualTo("2026-11-20T10:20:30+08:00");
        mockMvc.perform(get("/api/recommendations/similar/{id}/export", newId).session(a1))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/recommendations/similar/{id}/export", id).session(a1))
                .andExpect(status().isNotFound());
    }

    // =========================================================================
    // 补充：快照不存在、角色越权、CSV 公式注入
    // =========================================================================

    @Test
    void snapshotNotFoundAndRoleWhitelist() throws Exception {
        MockHttpSession a1 = login("a1");
        mockMvc.perform(get("/api/recommendations/similar/{id}/export", UUID.randomUUID()).session(a1))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/recommendations/similar").session(login("librarian")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/recommendations/similar").session(login("buyer")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/recommendations/similar"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void csvEscapesFormulaInjectionInBookTitle() throws Exception {
        Book malicious = new Book();
        malicious.setTitle("=1+1");
        malicious.setCategory("综合");
        malicious.setTotalCount(1);
        malicious.setAvailableCount(1);
        malicious.setVersion(1L);
        bookMapper.insert(malicious);

        Account a2 = findAccount("a2");
        addHistoricalLoan(a2.getUserId(), malicious.getBookId(), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 8));

        MockHttpSession a1 = login("a1");
        JsonNode root = queryRoot(a1);
        String snapshotId = root.get("snapshot_id").asText();
        assertThat(ids(root.get("items"))).contains(malicious.getBookId());

        MvcResult export = mockMvc.perform(get("/api/recommendations/similar/{id}/export", snapshotId)
                        .session(a1))
                .andExpect(status().isOk())
                .andReturn();
        String csv = new String(export.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csv).contains("'=1+1");
        assertThat(csv).doesNotContain("\r\n" + malicious.getBookId() + ",=1+1,");
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private JsonNode query(MockHttpSession session) throws Exception {
        return queryRoot(session).get("items");
    }

    private JsonNode queryRoot(MockHttpSession session) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/recommendations/similar").session(session))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void assertOrder(JsonNode items, long... expectedIds) {
        List<Long> expected = new ArrayList<>();
        for (long expectedId : expectedIds) {
            expected.add(expectedId);
        }
        assertThat(ids(items)).containsExactlyElementsOf(expected);
    }

    private void assertItem(
            JsonNode item,
            long bookId,
            int availableCount,
            int supportCount,
            int maxOverlap,
            String... expectedEvidence
    ) {
        assertThat(item.get("book_id").asLong()).isEqualTo(bookId);
        assertThat(item.get("available_count").asInt()).isEqualTo(availableCount);
        assertThat(item.get("support_count").asInt()).isEqualTo(supportCount);
        assertThat(item.get("max_overlap").asInt()).isEqualTo(maxOverlap);

        List<String> actual = new ArrayList<>();
        for (JsonNode evidence : item.get("evidence")) {
            StringBuilder text = new StringBuilder(evidence.get("display_code").asText()).append(':');
            JsonNode commonBooks = evidence.get("common_books");
            for (int i = 0; i < commonBooks.size(); i++) {
                if (i > 0) {
                    text.append(',');
                }
                text.append(commonBooks.get(i).get("book_id").asLong());
            }
            actual.add(text.toString());
        }
        assertThat(actual).containsExactly(expectedEvidence);
    }

    private List<Long> ids(JsonNode items) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode item : items) {
            ids.add(item.get("book_id").asLong());
        }
        return ids;
    }

    private void checkout(MockHttpSession session, long bookId) throws Exception {
        mockMvc.perform(post("/api/circulation/checkout")
                        .with(csrf(mockMvc, session))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "bookId", bookId,
                                "requestId", UUID.randomUUID().toString()
                        ))))
                .andExpect(status().isOk());
    }

    private void checkin(MockHttpSession session, long loanId) throws Exception {
        mockMvc.perform(post("/api/circulation/checkin")
                        .with(csrf(mockMvc, session))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "loanId", loanId,
                                "requestId", UUID.randomUUID().toString()
                        ))))
                .andExpect(status().isOk());
    }

    private void addHistoricalLoan(Long studentId, Long bookId, LocalDate borrowedOn, LocalDate returnedOn) {
        jdbcTemplate.update(
                "INSERT INTO loan (student_id, book_id, borrowed_on, due_on, returned_on) VALUES (?, ?, ?, ?, ?)",
                studentId, bookId, borrowedOn, borrowedOn.plusDays(14), returnedOn
        );
    }

    private MockHttpSession login(String loginName) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "loginName", loginName,
                                "password", DEFAULT_PWD
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private Account findAccount(String loginName) {
        Account account = accountMapper.selectOne(
                Wrappers.<Account>lambdaQuery().eq(Account::getLoginName, loginName));
        assertThat(account).isNotNull();
        return account;
    }
}
