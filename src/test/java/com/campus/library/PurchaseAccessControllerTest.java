package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.service.PurchaseSuggestionService;
import com.campus.library.service.PurchaseSuggestionService.SuggestionList;
import com.campus.library.service.PurchaseSuggestionService.SuggestionView;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PurchaseAccessControllerTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private SeedDatasetService seed;
    @MockitoBean private PurchaseSuggestionService suggestions;

    @BeforeEach
    void resetDataset() {
        seed.seedDataset(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pending_sync", "unavailable"})
    void buyerCanDistinguishMissingSuggestionsFromSuccessfulZero(String state) throws Exception {
        when(suggestions.listSuggestions()).thenReturn(new SuggestionList(state, List.of(
                new SuggestionView(112, "学术写作", 2, 1, 1, 0, "ok", OffsetDateTime.now()),
                new SuggestionView(115, "人工智能概论", 1, 1, 3, null, state, null))));

        mvc.perform(get("/api/purchase/suggestions").session(login("buyer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(state))
                .andExpect(jsonPath("$.items[0].suggested_qty").value(0))
                .andExpect(jsonPath("$.items[0].sync_state").value("ok"))
                .andExpect(jsonPath("$.items[0].computed_at").isNotEmpty())
                .andExpect(jsonPath("$.items[1].book_id").value(115))
                .andExpect(jsonPath("$.items[1].suggested_qty").value(nullValue()))
                .andExpect(jsonPath("$.items[1].computed_at").value(nullValue()))
                .andExpect(jsonPath("$.items[1].sync_state").value(state));
    }

    @Test
    void deniedRequestsCannotScheduleCloudRefreshes() throws Exception {
        mvc.perform(get("/api/purchase/suggestions")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/purchase/suggestions").session(login("a1"))).andExpect(status().isForbidden());
        verifyNoInteractions(suggestions);
    }

    private MockHttpSession login(String name) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/auth/login").with(csrf(mvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("loginName", name, "password", "CampusLib#2026"))))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }
}
