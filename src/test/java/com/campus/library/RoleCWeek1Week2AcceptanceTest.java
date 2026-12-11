package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.ArrayList;
import java.util.HashMap;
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
import org.springframework.test.web.servlet.MvcResult;

/**
 * 角色 C 第 1—2 周验收测试：
 * C-W1-1 / DU-02（CAT-01、CAT-02 + 检索分页过滤边界）
 * C-W2-1 / DU-05（RANK-01、MAJ-01）
 * C-W2-2 封面降级（当前尚无 DU-09 签发实现，应返回占位标识且不阻塞列表）
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoleCWeek1Week2AcceptanceTest {

    private static final String DEFAULT_PWD = "CampusLib#2026";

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

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    // =========================================================================
    // C-W1-1 / DU-02：CAT-01 登记新书后库存与版本正确
    // =========================================================================

    @Test
    void cat01_registerNewBookThenQueryShowsStockAndVersion() throws Exception {
        MockHttpSession librarian = login("librarian");

        MvcResult created = mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "校园读本",
                                "category", "综合",
                                "totalCount", 1,
                                "requestId", UUID.randomUUID().toString()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("校园读本"))
                .andExpect(jsonPath("$.category").value("综合"))
                .andExpect(jsonPath("$.total_count").value(1))
                .andExpect(jsonPath("$.available_count").value(1))
                .andExpect(jsonPath("$.version").value(1))
                .andReturn();

        long bookId = objectMapper.readTree(created.getResponse().getContentAsString())
                .get("book_id").asLong();
        assertThat(bookId).isGreaterThanOrEqualTo(116L);

        Book stored = bookMapper.selectById(bookId);
        assertThat(stored).isNotNull();
        assertThat(stored.getTotalCount()).isEqualTo(1);
        assertThat(stored.getAvailableCount()).isEqualTo(1);
        assertThat(stored.getVersion()).isEqualTo(1L);

        mockMvc.perform(get("/api/books")
                        .param("keyword", "校园读本")
                        .session(librarian))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].book_id").value(bookId))
                .andExpect(jsonPath("$.items[0].available_count").value(1));
    }

    @Test
    void cat01_sameRequestIdReplayDoesNotRegisterTwice() throws Exception {
        MockHttpSession librarian = login("librarian");
        String requestId = UUID.randomUUID().toString();
        String body = objectMapper.writeValueAsString(Map.of(
                "title", "幂等登记书",
                "category", "综合",
                "totalCount", 2,
                "requestId", requestId
        ));

        MvcResult first = mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        long firstBookId = objectMapper.readTree(first.getResponse().getContentAsString())
                .get("book_id").asLong();

        // 同一 request_id、同一参数重放：复用首次回执，不产生第二本书
        MvcResult second = mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        long secondBookId = objectMapper.readTree(second.getResponse().getContentAsString())
                .get("book_id").asLong();

        assertThat(secondBookId).isEqualTo(firstBookId);
        long sameTitleCount = bookMapper.selectCount(
                Wrappers.<Book>lambdaQuery().eq(Book::getTitle, "幂等登记书"));
        assertThat(sameTitleCount).isEqualTo(1L);
    }

    // =========================================================================
    // C-W1-1 / DU-02：CAT-02 非图书馆管理员不能登记/改可借量
    // =========================================================================

    @Test
    void cat02_buyerAndStudentCannotRegisterAndStockUnchanged() throws Exception {
        long booksBefore = bookMapper.selectCount(null);
        Book book115Before = bookMapper.selectById(115L);

        MockHttpSession buyer = login("buyer");
        mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "采购员私登",
                                "category", "综合",
                                "totalCount", 1
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error_code").value("FORBIDDEN"));

        MockHttpSession student = login("a1");
        mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "学生私登",
                                "category", "综合",
                                "totalCount", 1
                        ))))
                .andExpect(status().isForbidden());

        assertThat(bookMapper.selectCount(null)).isEqualTo(booksBefore);
        Book book115After = bookMapper.selectById(115L);
        assertThat(book115After.getAvailableCount()).isEqualTo(book115Before.getAvailableCount());
        assertThat(book115After.getVersion()).isEqualTo(book115Before.getVersion());
    }

    @Test
    void cat02_registrationIgnoresClientSuppliedAvailableCount() throws Exception {
        MockHttpSession librarian = login("librarian");

        // 前端历史模板会同时带 availableCount；登记语义只认 total_count，
        // 初始可借量必须等于馆藏总数，不能被客户端单独改写。
        MvcResult created = mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "禁改库存书",
                                "category", "综合",
                                "totalCount", 2,
                                "availableCount", 99
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.total_count").value(2))
                .andExpect(jsonPath("$.available_count").value(2))
                .andReturn();

        long bookId = objectMapper.readTree(created.getResponse().getContentAsString())
                .get("book_id").asLong();
        assertThat(bookMapper.selectById(bookId).getAvailableCount()).isEqualTo(2);
    }

    // =========================================================================
    // C-W1-1 / DU-02：检索过滤、分页、页大小上限
    // =========================================================================

    @Test
    void cat01_catalogFiltersAndStablePagination() throws Exception {
        MockHttpSession student = login("a1");

        // 默认每页 20 条：初始 15 本书全部返回，按 book_id 升序
        MvcResult all = mockMvc.perform(get("/api/books").session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.page_size").value(20))
                .andExpect(jsonPath("$.total").value(15))
                .andReturn();
        assertThat(bookIds(all)).containsExactly(101, 102, 103, 104, 105, 106, 107, 108, 109, 110,
                111, 112, 113, 114, 115);

        // 关键词过滤（包含匹配）
        MvcResult keyword = mockMvc.perform(get("/api/books")
                        .param("keyword", "数据")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andReturn();
        assertThat(bookIds(keyword)).containsExactly(103, 109);

        // 分类过滤
        MvcResult category = mockMvc.perform(get("/api/books")
                        .param("category", "数学")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andReturn();
        assertThat(bookIds(category)).containsExactly(102, 110, 111);

        // 关键词 + 分类同时生效
        MvcResult combined = mockMvc.perform(get("/api/books")
                        .param("keyword", "系统")
                        .param("category", "计算机")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andReturn();
        assertThat(bookIds(combined)).containsExactly(103);

        // 第 2 页、每页 5 条：101~105 之后是 106~110
        MvcResult page2 = mockMvc.perform(get("/api/books")
                        .param("page", "2")
                        .param("size", "5")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.page_size").value(5))
                .andExpect(jsonPath("$.total").value(15))
                .andExpect(jsonPath("$.total_pages").value(3))
                .andReturn();
        assertThat(bookIds(page2)).containsExactly(106, 107, 108, 109, 110);

        // 超过上限按 50 截断；详细设计的 page_size 写法同样可用
        mockMvc.perform(get("/api/books")
                        .param("page_size", "999")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page_size").value(50));

        // 页码非正整数拒绝
        mockMvc.perform(get("/api/books")
                        .param("page", "0")
                        .session(student))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_code").value("INVALID_ARGUMENT"));

        // 通配符按普通字符处理，不应匹配全部书目
        mockMvc.perform(get("/api/books")
                        .param("keyword", "%")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    // =========================================================================
    // C-W2-1 / DU-05：RANK-01 借阅榜 Top 10，归还不减次数
    // =========================================================================

    @Test
    void rank01_rankingTop10OrderCountsAndReturnDoesNotDecrease() throws Exception {
        MockHttpSession librarian = login("librarian");

        MvcResult ranking = mockMvc.perform(get("/api/analysis/ranking").session(librarian))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(10))
                .andExpect(jsonPath("$.items[0].rank").value(1))
                .andExpect(jsonPath("$.items[0].book_id").value(101))
                .andExpect(jsonPath("$.items[0].borrow_count").value(2))
                .andExpect(jsonPath("$.items[1].book_id").value(102))
                .andExpect(jsonPath("$.items[1].borrow_count").value(2))
                .andExpect(jsonPath("$.items[2].book_id").value(103))
                .andExpect(jsonPath("$.items[2].borrow_count").value(2))
                .andExpect(jsonPath("$.items[9].book_id").value(110))
                .andReturn();
        assertThat(bookIds(ranking)).containsExactly(101, 102, 103, 104, 105, 106, 107, 108, 109, 110);

        // 归还 A1 的 102（L02）后，累计成功借阅次数不变，榜单顺序不变
        mockMvc.perform(post("/api/circulation/checkin")
                        .with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "loanId", 2,
                                "requestId", UUID.randomUUID().toString()
                        ))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/analysis/ranking").session(librarian))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[1].book_id").value(102))
                .andExpect(jsonPath("$.items[1].borrow_count").value(2));
    }

    // =========================================================================
    // C-W2-1 / DU-05：MAJ-01 专业推荐按同专业统计并排除本人在借
    // =========================================================================

    @Test
    void maj01_majorRecommendationMatchesSpec() throws Exception {
        MockHttpSession a1 = login("a1");

        MvcResult result = mockMvc.perform(get("/api/analysis/major-recommendation").session(a1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.major_code").value("SE"))
                .andExpect(jsonPath("$.major_name").value("软件工程"))
                .andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.items[0].book_id").value(101))
                .andExpect(jsonPath("$.items[0].borrow_count").value(2))
                .andExpect(jsonPath("$.items[1].book_id").value(103))
                .andExpect(jsonPath("$.items[1].borrow_count").value(1))
                .andExpect(jsonPath("$.items[2].book_id").value(104))
                .andExpect(jsonPath("$.items[2].available_count").value(0))
                .andExpect(jsonPath("$.items[3].book_id").value(105))
                .andReturn();

        assertThat(bookIds(result)).containsExactly(101, 103, 104, 105);
        // 102 是 A1 当前在借，必须排除
        assertThat(bookIds(result)).doesNotContain(102);
        // 允许可借数量为 0 的 104 保留，由页面显示不可借
        assertThat(result.getResponse().getContentAsString()).contains("\"book_id\":104");
    }

    @Test
    void maj02_studentWithoutMajorGetsClearPrompt() throws Exception {
        Account a1 = findAccount("a1");
        accountMapper.update(
                null,
                Wrappers.<Account>lambdaUpdate()
                        .eq(Account::getUserId, a1.getUserId())
                        .set(Account::getMajorId, null)
        );

        MockHttpSession a1Session = login("a1");
        mockMvc.perform(get("/api/analysis/major-recommendation").session(a1Session))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error_code").value("MAJOR_NOT_SET"));
    }

    // =========================================================================
    // 角色白名单：越权全部拦截
    // =========================================================================

    @Test
    void roleWhitelistBlocksCrossRoleAccess() throws Exception {
        MockHttpSession a1 = login("a1");
        MockHttpSession librarian = login("librarian");
        MockHttpSession buyer = login("buyer");
        MockHttpSession sysadmin = login("sysadmin");

        // 学生不能看借阅榜；图书馆管理员不能看专业推荐
        mockMvc.perform(get("/api/analysis/ranking").session(a1))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/analysis/major-recommendation").session(librarian))
                .andExpect(status().isForbidden());

        // 采购员、系统管理员均不能查馆藏，也不能看专业推荐
        mockMvc.perform(get("/api/books").session(buyer))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/books").session(sysadmin))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/analysis/major-recommendation").session(buyer))
                .andExpect(status().isForbidden());

        // 未登录直接 401
        mockMvc.perform(get("/api/books"))
                .andExpect(status().isUnauthorized());
    }

    // =========================================================================
    // C-W2-2：无 DU-09 签发实现时，封面降级为占位且不阻塞馆藏
    // =========================================================================

    @Test
    void cw22_coversFallBackToPlaceholderWithoutBlockingCatalog() throws Exception {
        MockHttpSession student = login("a1");

        MvcResult result = mockMvc.perform(get("/api/books")
                        .param("size", "50")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(15))
                .andExpect(jsonPath("$.items[0].cover_asset_id").isNumber())
                .andExpect(jsonPath("$.items[0].cover_url").doesNotExist())
                .andExpect(jsonPath("$.items[0].cover_placeholder").value(true))
                .andExpect(jsonPath("$.items[0].cover_status").value("sign_unavailable"))
                .andReturn();

        // 15 本书全部有封面元数据，但当前无 AssetUrlSigner 实现，全部占位
        JsonNode items = objectMapper.readTree(result.getResponse().getContentAsString()).get("items");
        for (JsonNode item : items) {
            assertThat(item.get("cover_placeholder").asBoolean()).isTrue();
            assertThat(item.get("cover_status").asText()).isEqualTo("sign_unavailable");
        }
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private List<Integer> bookIds(MvcResult result) throws Exception {
        JsonNode items = objectMapper.readTree(result.getResponse().getContentAsString()).get("items");
        List<Integer> ids = new ArrayList<>();
        for (JsonNode item : items) {
            ids.add(item.get("book_id").asInt());
        }
        return ids;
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
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(json.get("login_name").asText()).isEqualTo(loginName);
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private Account findAccount(String loginName) {
        Account account = accountMapper.selectOne(
                Wrappers.<Account>lambdaQuery().eq(Account::getLoginName, loginName));
        assertThat(account).isNotNull();
        return account;
    }
}
