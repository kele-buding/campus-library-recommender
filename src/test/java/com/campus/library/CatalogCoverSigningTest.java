package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.entity.Book;
import com.campus.library.mapper.BookMapper;
import com.campus.library.service.AssetUrlSigner;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * C-W2-2 封面接入契约测试：
 * 模拟角色 B 的 DU-09 签发实现，验证签名成功、返回空、抛异常三种情况
 * 都能被馆藏列表正确消费，且单张封面异常不影响整页数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(CatalogCoverSigningTest.StubSignerConfig.class)
class CatalogCoverSigningTest {

    private static final String DEFAULT_PWD = "CampusLib#2026";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;
    @Autowired
    private BookMapper bookMapper;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    @Test
    void cw22_signedEmptyAndFailedSigningAreHandledPerBook() throws Exception {
        long assetId101 = bookMapper.selectById(101L).getCoverAssetId();
        long assetId102 = bookMapper.selectById(102L).getCoverAssetId();
        long assetId103 = bookMapper.selectById(103L).getCoverAssetId();
        StubSignerConfig.missingAssetId = assetId102;
        StubSignerConfig.failingAssetId = assetId103;

        MockHttpSession student = login("a1");
        MvcResult result = mockMvc.perform(get("/api/books")
                        .param("size", "50")
                        .session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(15))
                .andReturn();

        JsonNode items = objectMapper.readTree(result.getResponse().getContentAsString()).get("items");
        JsonNode book101 = findItem(items, 101L);
        JsonNode book102 = findItem(items, 102L);
        JsonNode book103 = findItem(items, 103L);

        // 签发成功：返回临时 URL 与过期时间
        assertThat(book101.get("cover_url").asText()).isEqualTo("https://obs.example/signed/" + assetId101);
        assertThat(book101.get("cover_placeholder").asBoolean()).isFalse();
        assertThat(book101.get("cover_status").asText()).isEqualTo("signed");
        assertThat(book101.get("cover_expires_at").asText()).isNotBlank();

        // 签发返回空：占位，不报错
        assertThat(book102.get("cover_url").isNull()).isTrue();
        assertThat(book102.get("cover_placeholder").asBoolean()).isTrue();
        assertThat(book102.get("cover_status").asText()).isEqualTo("sign_unavailable");

        // 签发抛异常：单本降级为 sign_failed，整页仍 200 且其余书目正常
        assertThat(book103.get("cover_url").isNull()).isTrue();
        assertThat(book103.get("cover_placeholder").asBoolean()).isTrue();
        assertThat(book103.get("cover_status").asText()).isEqualTo("sign_failed");
        assertThat(findItem(items, 104L).get("cover_status").asText()).isEqualTo("signed");
    }

    private JsonNode findItem(JsonNode items, long bookId) {
        for (JsonNode item : items) {
            if (item.get("book_id").asLong() == bookId) {
                return item;
            }
        }
        throw new AssertionError("book " + bookId + " not found in catalog response");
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

    @TestConfiguration
    static class StubSignerConfig {

        static volatile long missingAssetId = -1L;
        static volatile long failingAssetId = -1L;

        @Bean
        AssetUrlSigner stubAssetUrlSigner() {
            return assetId -> {
                if (assetId == missingAssetId) {
                    return Optional.empty();
                }
                if (assetId == failingAssetId) {
                    throw new IllegalStateException("simulated OBS timeout");
                }
                return Optional.of(new AssetUrlSigner.SignedAssetUrl(
                        "https://obs.example/signed/" + assetId,
                        OffsetDateTime.parse("2026-11-20T10:05:00+08:00")
                ));
            };
        }
    }
}
