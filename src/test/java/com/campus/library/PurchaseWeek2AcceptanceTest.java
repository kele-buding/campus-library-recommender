package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.LoanMapper;
import com.campus.library.mapper.PurchaseResultMapper;
import com.campus.library.service.FunctionGraphClient;
import com.campus.library.service.PurchaseSuggestionService;
import com.campus.library.service.PurchaseSuggestionService.CloudSuggestion;
import com.campus.library.service.PurchaseSuggestionService.Snapshot;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:week2_purchase;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PurchaseWeek2AcceptanceTest {

    private static final long BOOK_ID = 115L;
    private static final Duration WAIT = Duration.ofSeconds(6);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private SeedDatasetService seed;
    @Autowired
    private PurchaseResultMapper results;
    @Autowired
    private BookMapper books;
    @Autowired
    private LoanMapper loans;
    @Autowired
    private PurchaseSuggestionService suggestions;
    @Autowired
    @Qualifier("purchaseRefreshExecutor")
    private ThreadPoolTaskExecutor purchaseExecutor;
    @MockitoBean
    private FunctionGraphClient functionGraph;

    @BeforeEach
    void reset() throws Exception {
        seed.seedDataset(true);
        when(functionGraph.invoke(eq("purchase"), any(Snapshot.class), eq(CloudSuggestion.class)))
                .thenAnswer(invocation -> calculate(invocation.getArgument(1)));
    }

    @AfterEach
    void finishQueuedWorkBeforeResettingTheCloudMock() {
        await().atMost(WAIT).until(() -> purchaseExecutor.getActiveCount() == 0
                && purchaseExecutor.getThreadPoolExecutor().getQueue().isEmpty());
    }

    @Test
    void pur01_checkoutAndCheckinRefreshCommittedVersions() throws Exception {
        MockHttpSession buyer = login("buyer");
        MockHttpSession student = login("a4");
        await().atMost(WAIT).untilAsserted(() -> assertSuggestion(buyer, 1, 2));

        long loanId = checkout(student);
        awaitSaved(2, 3);
        assertSuggestion(buyer, 2, 3);

        checkin(student, loanId);
        awaitSaved(3, 2);
        assertSuggestion(buyer, 3, 2);
    }

    @Test
    @DirtiesContext
    void pur02_delayedOldResultAndCloudTimeoutKeepCurrentViewAndLoanState() throws Exception {
        CountDownLatch oldRequestStarted = new CountDownLatch(1);
        CountDownLatch releaseOldRequest = new CountDownLatch(1);
        when(functionGraph.invoke(eq("purchase"), any(Snapshot.class), eq(CloudSuggestion.class)))
                .thenAnswer(invocation -> {
                    Snapshot snapshot = invocation.getArgument(1);
                    if (snapshot.bookId() == BOOK_ID && snapshot.version() == 1) {
                        oldRequestStarted.countDown();
                        assertThat(releaseOldRequest.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                    }
                    if (snapshot.bookId() == BOOK_ID && snapshot.version() == 3) {
                        throw new TimeoutException("test cloud timeout");
                    }
                    return calculate(snapshot);
                });
        MockHttpSession buyer = login("buyer");
        MockHttpSession student = login("a4");

        long loanId;
        try (var caller = Executors.newSingleThreadExecutor()) {
            var oldRefresh = caller.submit(() -> {
                suggestions.refresh(BOOK_ID, 1);
                return null;
            });
            try {
                assertThat(oldRequestStarted.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                JsonNode pending = findSuggestion(buyer, BOOK_ID);
                assertThat(pending.path("sync_state").asText()).isEqualTo("pending_sync");
                assertThat(pending.path("suggested_qty").isNull()).isTrue();

                loanId = checkout(student);
                awaitSaved(2, 3);
            } finally {
                releaseOldRequest.countDown();
            }
            oldRefresh.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
        }
        assertSuggestion(buyer, 2, 3);

        checkin(student, loanId);
        await().atMost(WAIT).untilAsserted(() -> {
            JsonNode unavailable = findSuggestion(buyer, BOOK_ID);
            assertThat(unavailable.path("version").asLong()).isEqualTo(3);
            assertThat(unavailable.path("sync_state").asText()).isEqualTo("unavailable");
            assertThat(unavailable.path("suggested_qty").isNull()).isTrue();
        });
        assertThat(books.selectById(BOOK_ID).getAvailableCount()).isEqualTo(1);
        assertThat(loans.selectById(loanId).getReturnedOn()).isNotNull();
        assertThat(results.selectById(BOOK_ID).getVersion()).isEqualTo(2);
    }

    @Test
    void pur03_equalReservationAndAvailableCountsReturnASuccessfulZero() throws Exception {
        long bookId = 112L;
        write("reservations", login("a4"), Map.of("bookId", bookId, "active", true,
                "requestId", UUID.randomUUID()));
        MockHttpSession buyer = login("buyer");

        await().atMost(WAIT).untilAsserted(() -> {
            JsonNode suggestion = findSuggestion(buyer, bookId);
            assertThat(suggestion.path("available_count").asInt()).isEqualTo(1);
            assertThat(suggestion.path("reservation_count").asInt()).isEqualTo(1);
            assertThat(suggestion.path("sync_state").asText()).isEqualTo("ok");
            assertThat(suggestion.path("suggested_qty").isIntegralNumber()).isTrue();
            assertThat(suggestion.path("suggested_qty").asInt()).isZero();
        });
    }

    private void assertSuggestion(MockHttpSession buyer, long version, int quantity) throws Exception {
        JsonNode suggestion = findSuggestion(buyer, BOOK_ID);
        assertThat(suggestion.path("version").asLong()).isEqualTo(version);
        assertThat(suggestion.path("sync_state").asText()).isEqualTo("ok");
        assertThat(suggestion.path("suggested_qty").asInt()).isEqualTo(quantity);
    }

    private void awaitSaved(long version, int quantity) {
        await().atMost(WAIT).untilAsserted(() -> assertThat(results.selectById(BOOK_ID)).satisfies(result -> {
            assertThat(result).isNotNull();
            assertThat(result.getVersion()).isEqualTo(version);
            assertThat(result.getSuggestedQty()).isEqualTo(quantity);
        }));
    }

    private JsonNode findSuggestion(MockHttpSession buyer, long bookId) throws Exception {
        MvcResult response = mvc.perform(get("/api/purchase/suggestions").session(buyer))
                .andExpect(status().isOk())
                .andReturn();
        for (JsonNode suggestion : body(response).path("items")) {
            if (suggestion.path("book_id").asLong() == bookId) {
                return suggestion;
            }
        }
        throw new AssertionError("no purchase row for book " + bookId);
    }

    private MockHttpSession login(String name) throws Exception {
        MvcResult response = mvc.perform(post("/api/auth/login").with(csrf(mvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("loginName", name, "password", "CampusLib#2026"))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) response.getRequest().getSession(false);
    }

    private long checkout(MockHttpSession student) throws Exception {
        return body(write("checkout", student, Map.of("bookId", BOOK_ID, "requestId", UUID.randomUUID())))
                .path("loan_id").asLong();
    }

    private void checkin(MockHttpSession student, long loanId) throws Exception {
        write("checkin", student, Map.of("loanId", loanId, "requestId", UUID.randomUUID()));
    }

    private MvcResult write(String path, MockHttpSession session, Map<String, Object> payload) throws Exception {
        return mvc.perform(post("/api/circulation/" + path).with(csrf(mvc, session))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(payload)))
                .andExpect(status().isOk())
                .andReturn();
    }

    private JsonNode body(MvcResult response) throws Exception {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

    private CloudSuggestion calculate(Snapshot snapshot) {
        int quantity = Math.toIntExact(Math.max(0, snapshot.reservationCount() - snapshot.availableCount()));
        return new CloudSuggestion(snapshot.bookId(), snapshot.version(), quantity);
    }
}
