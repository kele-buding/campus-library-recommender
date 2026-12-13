package com.campus.library;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.campus.library.config.AppProperties;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.PurchaseResultMapper;
import com.campus.library.service.CloudInvocationBudget;
import com.campus.library.service.FunctionGraphClient;
import com.campus.library.service.PurchaseSuggestionService;
import com.campus.library.service.PurchaseSuggestionService.CloudSuggestion;
import com.campus.library.service.PurchaseSuggestionService.Snapshot;
import com.campus.library.service.SeedDatasetService;
import java.io.IOException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "test.database-name=purchase_service",
        "app.cloud.monthly-budget-limit=1"
})
@ActiveProfiles("test")
class PurchaseSuggestionServiceTest {

    private static final Snapshot INITIAL = new Snapshot(115, 1, 1, 3);

    @Autowired private SeedDatasetService seed;
    @Autowired private BookMapper books;
    @Autowired private PurchaseResultMapper results;
    @Autowired private CloudInvocationBudget budget;
    @Autowired private TransactionTemplate transactions;
    @Autowired private JdbcTemplate jdbc;
    private final FunctionGraphClient cloud = mock(FunctionGraphClient.class);
    private PurchaseSuggestionService suggestions;

    @BeforeEach
    void resetDataset() {
        seed.seedDataset(true);
        jdbc.update("UPDATE cloud_invocation_budget SET usage_month = NULL, used_count = 0 WHERE singleton_id = 1");
        // 其余书目已有同版本结果，刷新只应请求 115。同步执行任务，避免依赖线程调度和睡眠。
        jdbc.update("""
                INSERT INTO purchase_result (book_id, version, suggested_qty, computed_at)
                SELECT book_id, version, 0, CURRENT_TIMESTAMP FROM book WHERE book_id <> 115
                """);
        suggestions = new PurchaseSuggestionService(results, books, cloud, budget, new AppProperties(),
                Runnable::run, transactions);
    }

    @Test
    void realModeRecomputesLegacyMockRowsEvenAtTheSameBookVersion() throws Exception {
        AppProperties realMode = new AppProperties();
        realMode.getCloud().setMockMode(false);
        var realSuggestions = new PurchaseSuggestionService(results, books, cloud, budget, realMode,
                Runnable::run, transactions);
        var row = results.findCurrentSuggestion(101L, true);
        assertThat(row.suggestedQty()).isZero();
        assertThat(results.findCurrentSuggestion(101L, false).suggestedQty()).isNull();
        var snapshot = new Snapshot(row.bookId(), row.version(), row.availableCount(), row.reservationCount());
        when(cloud.invoke("purchase", snapshot, CloudSuggestion.class))
                .thenReturn(new CloudSuggestion(row.bookId(), row.version(), 0));
        realSuggestions.refresh(row.bookId(), row.version());
        verify(cloud).invoke("purchase", snapshot, CloudSuggestion.class);
        assertThat(results.findCurrentSuggestion(101L, false).suggestedQty()).isZero();
        assertThat(results.findCurrentSuggestion(101L, true).suggestedQty()).isNull();
    }

    @Test
    void delayedReplyCannotOverwriteTheNewerSavedVersion() throws Exception {
        Snapshot borrowed = new Snapshot(115, 2, 0, 3);
        when(cloud.invoke("purchase", borrowed, CloudSuggestion.class))
                .thenReturn(new CloudSuggestion(115L, 2L, 3));
        when(cloud.invoke("purchase", INITIAL, CloudSuggestion.class)).thenAnswer(call -> {
            jdbc.update("UPDATE book SET version = 2, available_count = 0 WHERE book_id = 115");
            suggestions.refresh(115, 2);
            return new CloudSuggestion(115L, 1L, 2);
        });

        suggestions.refresh(115, 1);
        var saved = results.selectById(115L);
        assertThat(saved.getVersion()).isEqualTo(2L);
        assertThat(saved.getSuggestedQty()).isEqualTo(3);
        assertThat(suggestions.listSuggestions().status()).isEqualTo("ok");
    }

    @Test
    void timeoutIsReportedAndRepeatedViewsDoNotImmediatelyRetry() throws Exception {
        when(cloud.invoke("purchase", INITIAL, CloudSuggestion.class)).thenThrow(new TimeoutException());
        assertThatThrownBy(() -> suggestions.refresh(115, 1)).isInstanceOf(TimeoutException.class);
        assertUnavailableWithoutRetry();
    }

    @Test
    void exhaustedBudgetBlocksNewRequestsButKeepsCurrentResults() {
        assertThat(budget.reserve()).isTrue();
        assertThat(budget.reserve()).isFalse();
        var view = suggestions.listSuggestions();
        assertThat(view.status()).isEqualTo("unavailable");
        assertThat(view.items()).filteredOn(row -> row.bookId() == 115).singleElement().satisfies(row -> {
            assertThat(row.syncState()).isEqualTo("unavailable");
            assertThat(row.suggestedQty()).isNull();
        });
        assertThat(view.items()).filteredOn(row -> row.bookId() != 115).hasSize(14).allSatisfy(row -> {
            assertThat(row.syncState()).isEqualTo("ok");
            assertThat(row.suggestedQty()).isZero();
        });
        verifyNoInteractions(cloud);
    }

    @Test
    void unavailableCloudLeavesTheQuantityUnknown() throws Exception {
        IOException unavailable = new IOException("FunctionGraph is not configured");
        when(cloud.invoke("purchase", INITIAL, CloudSuggestion.class)).thenThrow(unavailable);
        assertThatThrownBy(() -> suggestions.refresh(115, 1)).hasCause(unavailable);
        assertUnavailableWithoutRetry();
    }

    @ParameterizedTest
    @CsvSource({"114,1,2", "115,2,2", "115,1,-1", "115,1,"})
    void invalidCloudReplyIsNeverStored(Long bookId, Long version, Integer quantity) throws Exception {
        when(cloud.invoke("purchase", INITIAL, CloudSuggestion.class))
                .thenReturn(new CloudSuggestion(bookId, version, quantity));
        assertThat(suggestions.listSuggestions().status()).isEqualTo("pending_sync");
        assertUnavailableWithoutRetry();
    }

    private void assertUnavailableWithoutRetry() throws Exception {
        assertThat(results.selectById(115L)).isNull();
        var view = suggestions.listSuggestions();
        assertThat(view.status()).isEqualTo("unavailable");
        assertThat(view.items()).filteredOn(row -> row.bookId() == 115).singleElement().satisfies(row -> {
            assertThat(row.syncState()).isEqualTo("unavailable");
            assertThat(row.suggestedQty()).isNull();
        });
        assertThat(suggestions.listSuggestions().status()).isEqualTo("unavailable");
        verify(cloud).invoke("purchase", INITIAL, CloudSuggestion.class);
    }
}
