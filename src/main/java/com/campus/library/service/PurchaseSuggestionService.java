package com.campus.library.service;

import com.campus.library.config.AppProperties;
import com.campus.library.entity.Book;
import com.campus.library.entity.PurchaseResult;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.PurchaseResultMapper;
import com.campus.library.mapper.PurchaseResultMapper.CurrentSuggestion;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PurchaseSuggestionService implements PurchaseSuggestionRefresher {

    private static final Logger log = LoggerFactory.getLogger(PurchaseSuggestionService.class);
    private static final String OK = "ok";
    private static final String PENDING = "pending_sync";
    private static final String UNAVAILABLE = "unavailable";
    private static final long RETRY_DELAY_NANOS = Duration.ofSeconds(10).toNanos();

    private final PurchaseResultMapper results;
    private final BookMapper books;
    private final FunctionGraphClient functionGraph;
    private final CloudInvocationBudget budget;
    private final boolean mockMode;
    private final TaskExecutor executor;
    private final TransactionTemplate transactions;
    private final Set<BookVersion> inFlight = ConcurrentHashMap.newKeySet();
    private final Map<Long, FailedAttempt> failures = new ConcurrentHashMap<>();

    public PurchaseSuggestionService(
            PurchaseResultMapper results,
            BookMapper books,
            FunctionGraphClient functionGraph,
            CloudInvocationBudget budget,
            AppProperties properties,
            @Qualifier("purchaseRefreshExecutor") TaskExecutor executor,
            TransactionTemplate transactions
    ) {
        this.results = results;
        this.books = books;
        this.functionGraph = functionGraph;
        this.budget = budget;
        this.mockMode = properties.getCloud().isMockMode();
        this.executor = executor;
        this.transactions = transactions;
    }

    /** 演示恢复提交后在独占锁内调用，旧版本的失败记录与排队标记不再适用。 */
    public void clearDemoState() {
        inFlight.clear();
        failures.clear();
    }

    public SuggestionList listSuggestions() {
        List<CurrentSuggestion> current = results.listCurrentSuggestions(mockMode);
        // 预算已用尽时仍可读取同版本结果，但不再为缺失项排队。实际发起调用前再原子扣减。
        boolean exhausted = current.stream().anyMatch(row -> row.suggestedQty() == null)
                && budget.getStatus().exhausted();
        List<SuggestionView> items = new ArrayList<>(current.size());
        boolean pending = false;
        boolean unavailable = false;
        for (CurrentSuggestion row : current) {
            String state = OK;
            if (row.suggestedQty() == null) {
                BookVersion version = new BookVersion(row.bookId(), row.version());
                if (exhausted || isCoolingDown(version)) {
                    state = UNAVAILABLE;
                    unavailable = true;
                } else {
                    schedule(version);
                    state = PENDING;
                    pending = true;
                }
            }
            items.add(new SuggestionView(row.bookId(), row.title(), row.version(), row.availableCount(),
                    row.reservationCount(), row.suggestedQty(), state, row.computedAt()));
        }
        String status = pending ? PENDING : unavailable ? UNAVAILABLE : OK;
        return new SuggestionList(status, items);
    }

    @Override
    public void refresh(long bookId, long bookVersion) throws TimeoutException {
        BookVersion version = new BookVersion(bookId, bookVersion);
        if (tryStart(version)) {
            runClaimedRefresh(version);
        }
    }

    private void schedule(BookVersion version) {
        if (!tryStart(version)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    runClaimedRefresh(version);
                } catch (TimeoutException | RuntimeException ex) {
                    log.warn("采购页刷新失败，book_id={}，version={}，error={}",
                            version.bookId(), version.version(), ex.getClass().getSimpleName());
                }
            });
        } catch (TaskRejectedException ex) {
            inFlight.remove(version);
        }
    }

    private boolean tryStart(BookVersion version) {
        return !isCoolingDown(version) && inFlight.add(version);
    }

    private boolean isCoolingDown(BookVersion version) {
        FailedAttempt failure = failures.get(version.bookId());
        return failure != null && failure.version() == version.version()
                && System.nanoTime() - failure.retryAfterNanos() < 0;
    }

    private void runClaimedRefresh(BookVersion version) throws TimeoutException {
        try {
            CurrentSuggestion row = results.findCurrentSuggestion(version.bookId(), mockMode);
            if (row == null || row.version() != version.version() || row.suggestedQty() != null) {
                return;
            }
            Snapshot snapshot = new Snapshot(row.bookId(), row.version(), row.availableCount(), row.reservationCount());
            CloudSuggestion response = functionGraph.invoke("purchase", snapshot, CloudSuggestion.class);
            if (response == null || response.bookId() == null || response.bookId() != snapshot.bookId()
                    || response.version() == null || response.version() != snapshot.version()
                    || response.suggestedQty() == null || response.suggestedQty() < 0) {
                throw new IllegalStateException("采购建议云端响应缺少有效快照标识或数量");
            }
            saveCurrentSuggestion(snapshot, response.suggestedQty());
            failures.computeIfPresent(version.bookId(),
                    (id, previous) -> previous.version() <= version.version() ? null : previous);
        } catch (TimeoutException ex) {
            markFailure(version);
            throw ex;
        } catch (IOException | RuntimeException ex) {
            markFailure(version);
            throw new IllegalStateException("采购建议刷新失败", ex);
        } finally {
            inFlight.remove(version);
        }
    }

    private void markFailure(BookVersion version) {
        FailedAttempt failed = new FailedAttempt(version.version(), System.nanoTime() + RETRY_DELAY_NANOS);
        failures.merge(version.bookId(), failed,
                (previous, next) -> previous.version() > next.version() ? previous : next);
    }

    private void saveCurrentSuggestion(Snapshot snapshot, int quantity) {
        // The cloud request must finish before acquiring the book lock used by circulation writers.
        transactions.executeWithoutResult(status -> {
            Book current = books.selectByIdForUpdate(snapshot.bookId());
            if (current == null || current.getVersion() != snapshot.version()) {
                return;
            }
            PurchaseResult stored = results.selectById(snapshot.bookId());
            if (stored != null && stored.getVersion() == snapshot.version() && stored.isMockMode() == mockMode) {
                return;
            }
            PurchaseResult updated = new PurchaseResult();
            updated.setBookId(snapshot.bookId());
            updated.setVersion(snapshot.version());
            updated.setSuggestedQty(quantity);
            updated.setMockMode(mockMode);
            updated.setComputedAt(OffsetDateTime.now());
            if (stored == null) {
                results.insert(updated);
            } else {
                results.updateById(updated);
            }
        });
    }

    public record SuggestionList(String status, List<SuggestionView> items) {}

    public record SuggestionView(
            @JsonProperty("book_id") long bookId,
            String title,
            long version,
            @JsonProperty("available_count") int availableCount,
            @JsonProperty("reservation_count") long reservationCount,
            @JsonProperty("suggested_qty") Integer suggestedQty,
            @JsonProperty("sync_state") String syncState,
            @JsonProperty("computed_at") OffsetDateTime computedAt
    ) {}

    public record Snapshot(
            @JsonProperty("book_id") long bookId,
            long version,
            @JsonProperty("available_count") int availableCount,
            @JsonProperty("reservation_count") long reservationCount
    ) {}

    public record CloudSuggestion(
            @JsonProperty("book_id") Long bookId,
            Long version,
            @JsonProperty("suggested_qty") Integer suggestedQty
    ) {}

    private record BookVersion(long bookId, long version) {}

    private record FailedAttempt(long version, long retryAfterNanos) {}
}
