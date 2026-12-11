package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.library.dto.CheckoutRequest;
import com.campus.library.entity.AuditLog;
import com.campus.library.entity.Book;
import com.campus.library.entity.Reservation;
import com.campus.library.mapper.AuditLogMapper;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.LoanMapper;
import com.campus.library.mapper.ReservationMapper;
import com.campus.library.service.AuthService;
import com.campus.library.service.CirculationService;
import com.campus.library.service.PurchaseSuggestionRefresher;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RoleAWeek2PurchaseRefreshTest.RefreshProbeConfiguration.class)
class RoleAWeek2PurchaseRefreshTest {

    private static final String CIRCULATION = "/api/circulation/";
    private static final long BOOK_ID = 115L;
    private static final Duration WAIT_LIMIT = Duration.ofSeconds(5);

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;
    @Autowired
    private AuthService authService;
    @Autowired
    private CirculationService circulationService;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private BookMapper bookMapper;
    @Autowired
    private LoanMapper loanMapper;
    @Autowired
    private AuditLogMapper auditLogMapper;
    @Autowired
    private RefreshProbe refresher;

    @BeforeEach
    void resetDataset() {
        refresher.calls.clear();
        refresher.timeoutGate = null;
        seedDatasetService.seedDataset(true);
    }

    @Test
    void checkoutReturnsBeforeRefreshTimeoutAndKeepsCommittedLoanAndAudit() throws Exception {
        MockHttpSession student = login("a4");
        long actorId = authService.requireAuthenticated(student, null).actorId();
        CountDownLatch releaseRefresh = new CountDownLatch(1);
        refresher.timeoutGate = releaseRefresh;

        long loanId;
        try (var caller = Executors.newSingleThreadExecutor()) {
            try {
                var finishedCheckout = caller.submit(() -> checkout(student, UUID.randomUUID())
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.available_count").value(0))
                        .andExpect(jsonPath("$.version").value(2))
                        .andReturn());

                assertNextRefresh(2L, 0, 3L);
                loanId = loanId(finishedCheckout.get(WAIT_LIMIT.toMillis(), TimeUnit.MILLISECONDS));
                assertThat(loanMapper.selectById(loanId).getStudentId()).isEqualTo(actorId);
                assertThat(purchaseAudits()).isEmpty();
            } finally {
                releaseRefresh.countDown();
            }
        }

        await().atMost(WAIT_LIMIT).untilAsserted(() -> assertThat(purchaseAudits()).singleElement().satisfies(log -> {
            assertThat(log.getActorId()).isEqualTo(actorId);
            assertThat(log.getResource()).isEqualTo("book:115:version:2");
            assertThat(log.getOutcome()).isEqualTo("timeout");
        }));
        assertThat(loanMapper.selectById(loanId).getReturnedOn()).isNull();
        assertThat(bookMapper.selectById(BOOK_ID).getAvailableCount()).isZero();
    }

    @Test
    void allFourChangesRefreshTheirCommittedVersionsWithoutReplaysOrRejections() throws Exception {
        MockHttpSession student = login("a4");
        UUID requestId = UUID.randomUUID();
        long loanId = loanId(checkout(student, requestId).andExpect(status().isOk()).andReturn());
        assertNextRefresh(2L, 0, 3L);

        checkout(student, requestId).andExpect(status().isOk()).andExpect(jsonPath("$.loan_id").value(loanId));
        checkout(login("a5"), UUID.randomUUID())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error_code").value("OUT_OF_STOCK"));

        write("checkin", student, Map.of("loanId", loanId, "requestId", UUID.randomUUID()))
                .andExpect(status().isOk());
        assertNextRefresh(3L, 1, 3L);

        write("reservations", student, Map.of("bookId", BOOK_ID, "active", true, "requestId", UUID.randomUUID()))
                .andExpect(status().isOk());
        assertNextRefresh(4L, 1, 4L);

        write("reservations", student, Map.of("bookId", BOOK_ID, "active", false, "requestId", UUID.randomUUID()))
                .andExpect(status().isOk());
        assertNextRefresh(5L, 1, 3L);

        assertThat(refresher.calls.poll(250, TimeUnit.MILLISECONDS)).isNull();
        await().atMost(WAIT_LIMIT).untilAsserted(() -> {
            List<AuditLog> audits = purchaseAudits();
            assertThat(audits).extracting(AuditLog::getOutcome).containsOnly("success");
            assertThat(audits).extracting(AuditLog::getResource).containsExactlyInAnyOrder(
                    "book:115:version:2", "book:115:version:3", "book:115:version:4", "book:115:version:5");
        });
    }

    @Test
    void rollbackDiscardsRefreshAndTheSameRequestCanBeRetried() throws Exception {
        MockHttpSession student = login("a4");
        AuthService.AuthContext actor = authService.requireAuthenticated(student, null);
        UUID requestId = UUID.randomUUID();

        transactionTemplate.executeWithoutResult(transaction -> {
            Map<String, Object> result = circulationService.checkout(actor, new CheckoutRequest(BOOK_ID, null, requestId));
            assertThat(result).containsEntry("available_count", 0);
            transaction.setRollbackOnly();
        });

        assertThat(refresher.calls.poll(250, TimeUnit.MILLISECONDS)).isNull();
        assertThat(purchaseAudits()).isEmpty();
        assertThat(bookMapper.selectById(BOOK_ID).getAvailableCount()).isEqualTo(1);
        assertThat(bookMapper.selectById(BOOK_ID).getVersion()).isEqualTo(1L);

        checkout(student, requestId).andExpect(status().isOk());
        assertNextRefresh(2L, 0, 3L);
        await().atMost(WAIT_LIMIT).untilAsserted(() -> assertThat(purchaseAudits()).hasSize(1));
    }

    private List<AuditLog> purchaseAudits() {
        return auditLogMapper.selectList(Wrappers.<AuditLog>lambdaQuery().eq(AuditLog::getAction, "purchase_refresh"));
    }

    private void assertNextRefresh(long version, int available, long reservations) throws InterruptedException {
        RefreshCall call = refresher.calls.poll(WAIT_LIMIT.toMillis(), TimeUnit.MILLISECONDS);
        assertThat(call).isEqualTo(new RefreshCall(BOOK_ID, version, version, available, reservations));
    }

    private long loanId(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("loan_id").asLong();
    }

    private ResultActions checkout(MockHttpSession student, UUID requestId) throws Exception {
        return write("checkout", student, Map.of("bookId", BOOK_ID, "requestId", requestId));
    }

    private ResultActions write(String operation, MockHttpSession session, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post(CIRCULATION + operation).with(csrf(mockMvc, session))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(body)));
    }

    private MockHttpSession login(String loginName) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("loginName", loginName, "password", "CampusLib#2026"))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    @TestConfiguration
    static class RefreshProbeConfiguration {

        @Bean
        @Primary
        RefreshProbe refreshProbe(BookMapper bookMapper, ReservationMapper reservationMapper) {
            return new RefreshProbe(bookMapper, reservationMapper);
        }
    }

    private static class RefreshProbe implements PurchaseSuggestionRefresher {

        private final BookMapper bookMapper;
        private final ReservationMapper reservationMapper;
        private final BlockingQueue<RefreshCall> calls = new LinkedBlockingQueue<>();
        private volatile CountDownLatch timeoutGate;

        RefreshProbe(BookMapper bookMapper, ReservationMapper reservationMapper) {
            this.bookMapper = bookMapper;
            this.reservationMapper = reservationMapper;
        }

        @Override
        public void refresh(long bookId, long bookVersion) throws TimeoutException {
            CountDownLatch gate = timeoutGate;
            Book book = bookMapper.selectById(bookId);
            long reservations = reservationMapper.selectCount(Wrappers.<Reservation>lambdaQuery()
                    .eq(Reservation::getBookId, bookId)
                    .isNull(Reservation::getCancelledAt));
            calls.add(new RefreshCall(bookId, bookVersion, book.getVersion(), book.getAvailableCount(), reservations));

            if (gate != null) {
                try {
                    if (!gate.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Test did not release the refresh probe");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Refresh probe interrupted", ex);
                }
                throw new TimeoutException("purchase refresh timed out");
            }
        }
    }

    private record RefreshCall(long bookId, long version, long storedVersion, int available, long reservations) {}
}
