package com.campus.library.service;

import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class PurchaseRefreshListener {

    private static final Logger log = LoggerFactory.getLogger(PurchaseRefreshListener.class);

    private final Optional<PurchaseSuggestionRefresher> refresher;
    private final TaskExecutor executor;
    private final AuthService authService;

    public PurchaseRefreshListener(
            Optional<PurchaseSuggestionRefresher> refresher,
            @Qualifier("purchaseRefreshExecutor") TaskExecutor executor,
            AuthService authService
    ) {
        this.refresher = refresher;
        this.executor = executor;
        this.authService = authService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCirculationChanged(BookCirculationChanged event) {
        refresher.ifPresent(implementation -> {
            try {
                executor.execute(() -> refresh(implementation, event));
            } catch (TaskRejectedException ex) {
                log.warn("采购刷新任务未入队，book_id={}，version={}", event.bookId(), event.bookVersion());
            }
        });
    }

    private void refresh(PurchaseSuggestionRefresher implementation, BookCirculationChanged event) {
        String outcome;
        try {
            implementation.refresh(event.bookId(), event.bookVersion());
            outcome = "success";
        } catch (TimeoutException ex) {
            outcome = "timeout";
        } catch (RuntimeException ex) {
            log.warn("采购建议刷新失败，book_id={}，version={}，error={}",
                    event.bookId(), event.bookVersion(), ex.getClass().getSimpleName());
            outcome = "failed";
        }

        String resource = "book:" + event.bookId() + ":version:" + event.bookVersion();
        authService.recordAudit(event.actorId(), "purchase_refresh", resource, outcome);
    }
}
