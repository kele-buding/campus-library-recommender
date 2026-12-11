package com.campus.library.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.campus.library.config.AppProperties;
import com.campus.library.entity.Book;
import com.campus.library.entity.PurchaseResult;
import com.campus.library.entity.Reservation;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.PurchaseResultMapper;
import com.campus.library.mapper.ReservationMapper;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PurchaseSuggestionService {

    private final BookMapper bookMapper;
    private final ReservationMapper reservationMapper;
    private final PurchaseResultMapper purchaseResultMapper;
    private final AppProperties appProperties;
    private final TransactionTemplate transactionTemplate;
    private final CloudQuotaService cloudQuotaService;
    private volatile boolean simulateTimeoutForTest = false;

    public PurchaseSuggestionService(
            BookMapper bookMapper,
            ReservationMapper reservationMapper,
            PurchaseResultMapper purchaseResultMapper,
            AppProperties appProperties,
            CloudQuotaService cloudQuotaService,
            PlatformTransactionManager transactionManager) {

        this.bookMapper = bookMapper;
        this.reservationMapper = reservationMapper;
        this.purchaseResultMapper = purchaseResultMapper;
        this.appProperties = appProperties;
        this.cloudQuotaService = cloudQuotaService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public String refreshBookSuggestion(Long bookId) {

        Book book = bookMapper.selectById(bookId);

        if (book == null) {
            return "unavailable";
        }

        Long activeReservations = reservationMapper.selectCount(
                new QueryWrapper<Reservation>()
                        .eq("book_id", bookId)
                        .isNull("cancelled_at")
        );

        long reservationCount =
                activeReservations == null ? 0 : activeReservations;

        long bookVersion = book.getVersion() == null
                ? 0 : book.getVersion();

        int availableCount = book.getAvailableCount() == null
                ? 0 : book.getAvailableCount();

        if (!appProperties.getCloud().isMockMode()) {
            return "unavailable";
        }

        if (!cloudQuotaService.tryConsume()) {
            return "unavailable";
        }

        CompletableFuture<Integer> future = CompletableFuture.supplyAsync(() -> {
            if (simulateTimeoutForTest) {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            return (int) Math.max(0, reservationCount - availableCount);
        });

        int suggestedQty;

        try {
            suggestedQty = future.get(2, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return "unavailable";
        } catch (Exception e) {
            future.cancel(true);
            return "unavailable";
        }

        return saveIfVersionMatches(
                bookId,
                bookVersion,
                suggestedQty
        ) ? "available" : "pending_sync";
    }

    private boolean saveIfVersionMatches(
            Long bookId,
            Long snapshotVersion,
            int suggestedQty) {

        Boolean saved = transactionTemplate.execute(status -> {

            Book currentBook = bookMapper.selectByIdForUpdate(bookId);

            if (currentBook == null
                    || !Objects.equals(
                    currentBook.getVersion(),
                    snapshotVersion)) {
                return false;
            }

            PurchaseResult result =
                    purchaseResultMapper.selectById(bookId);

            if (result == null) {
                result = new PurchaseResult();
                result.setBookId(bookId);
            }

            result.setVersion(snapshotVersion);
            result.setSuggestedQty(suggestedQty);
            result.setComputedAt(OffsetDateTime.now(ZoneOffset.UTC));

            if (purchaseResultMapper.selectById(bookId) == null) {
                purchaseResultMapper.insert(result);
            } else {
                purchaseResultMapper.updateById(result);
            }

            return true;
        });

        return Boolean.TRUE.equals(saved);
    }
}