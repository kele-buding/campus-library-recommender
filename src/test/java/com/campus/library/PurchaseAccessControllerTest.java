package com.campus.library;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.service.SeedDatasetService;
import com.campus.library.service.PurchaseSuggestionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PurchaseAccessControllerTest {

    private static final String DEFAULT_PWD = "CampusLib#2026";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SeedDatasetService seedDatasetService;

    @MockitoBean
    private PurchaseSuggestionService purchaseSuggestionService;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    @Test
    void pendingSyncStatusIsReturnedWhenCloudWritebackIsPending() throws Exception {
        org.mockito.Mockito
                .when(purchaseSuggestionService.refreshBookSuggestion(
                        org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn("pending_sync");

        MockHttpSession buyerSession = login("buyer", DEFAULT_PWD);

        mockMvc.perform(get("/api/purchase/suggestions").session(buyerSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("pending_sync"));
    }

    @Test
    void unavailableStatusIsReturnedWhenCloudServiceIsUnavailable() throws Exception {
        org.mockito.Mockito
                .when(purchaseSuggestionService.refreshBookSuggestion(
                        org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn("unavailable");

        MockHttpSession buyerSession = login("buyer", DEFAULT_PWD);

        mockMvc.perform(get("/api/purchase/suggestions").session(buyerSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("unavailable"));
    }

    private MockHttpSession login(String loginName, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "loginName", loginName,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        return (MockHttpSession) result.getRequest().getSession(false);
    }
}