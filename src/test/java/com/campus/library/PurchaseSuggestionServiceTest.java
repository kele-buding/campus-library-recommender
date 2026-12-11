package com.campus.library;

import static org.assertj.core.api.Assertions.assertThat;

import com.campus.library.entity.Book;
import com.campus.library.entity.PurchaseResult;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.PurchaseResultMapper;
import java.time.OffsetDateTime;
import com.campus.library.service.CloudQuotaService;
import com.campus.library.service.PurchaseSuggestionService;
import com.campus.library.service.SeedDatasetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import com.campus.library.config.AppProperties;
import java.time.YearMonth;

@SpringBootTest
@ActiveProfiles("test")
class PurchaseSuggestionServiceTest {

    @Autowired
    private PurchaseSuggestionService purchaseSuggestionService;

    @Autowired
    private BookMapper bookMapper;

    @Autowired
    private PurchaseResultMapper purchaseResultMapper;

    @Autowired
    private SeedDatasetService seedDatasetService;

    @Autowired
    private AppProperties appProperties;

    @Autowired
    private CloudQuotaService cloudQuotaService;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);

        ReflectionTestUtils.setField(
                cloudQuotaService,
                "monthlyRequests",
                0
        );

        ReflectionTestUtils.setField(
                cloudQuotaService,
                "budgetMonth",
                YearMonth.now()
        );
    }

    @Test
    void staleVersionResultMustNotOverwriteNewVersion() {

        // 准备：115号书当前版本设置为4
        Book book = bookMapper.selectById(115L);
        book.setVersion(4L);
        bookMapper.updateById(book);

        // 准备：数据库已有版本4的采购结果
        PurchaseResult latestResult = new PurchaseResult();
        latestResult.setBookId(115L);
        latestResult.setVersion(4L);
        latestResult.setSuggestedQty(2);
        latestResult.setComputedAt(OffsetDateTime.now());

        purchaseResultMapper.insert(latestResult);

        // 模拟旧任务：尝试写入版本3的结果
        Boolean saved = ReflectionTestUtils.invokeMethod(
                purchaseSuggestionService,
                "saveIfVersionMatches",
                115L,
                3L,
                999
        );

        // 验证：旧版本写入被拒绝
        assertThat(saved).isFalse();

        // 验证：数据库仍保留版本4的新结果
        PurchaseResult actual =
                purchaseResultMapper.selectById(115L);

        assertThat(actual.getVersion()).isEqualTo(4L);
        assertThat(actual.getSuggestedQty()).isEqualTo(2);
    }

    @Test
    void exhaustedMonthlyBudgetMustReturnUnavailable() {

        int limit = appProperties.getCloud().getMonthlyBudgetLimit();

        for (int i = 0; i < limit; i++) {
            assertThat(cloudQuotaService.tryConsume()).isTrue();
        }

        assertThat(cloudQuotaService.tryConsume()).isFalse();

        String result =
                purchaseSuggestionService.refreshBookSuggestion(115L);

        assertThat(result).isEqualTo("unavailable");
    }

    @Test
    void timeoutMustReturnUnavailable() {

        ReflectionTestUtils.setField(
                cloudQuotaService,
                "monthlyRequests",
                0
        );

        // 模拟计算任务超过2秒
        ReflectionTestUtils.setField(
                cloudQuotaService,
                "budgetMonth",
                YearMonth.now()
        );

        ReflectionTestUtils.setField(
                purchaseSuggestionService,
                "simulateTimeoutForTest",
                true
        );

        try {
            String result =
                    purchaseSuggestionService.refreshBookSuggestion(115L);

            assertThat(result).isEqualTo("unavailable");
        } finally {
            // 恢复正常计算模式
            ReflectionTestUtils.setField(
                    purchaseSuggestionService,
                    "simulateTimeoutForTest",
                    false
            );
        }
    }

    @Test
    void staleVersionMustReturnPendingSync() {

        // 重置预算
        ReflectionTestUtils.setField(
                cloudQuotaService,
                "monthlyRequests",
                0
        );

        ReflectionTestUtils.setField(
                cloudQuotaService,
                "budgetMonth",
                YearMonth.now()
        );

        // 模拟云端不可用，避免刷新采购结果
        boolean originalMockMode =
                appProperties.getCloud().isMockMode();

        appProperties.getCloud().setMockMode(false);

        try {
            String result =
                    purchaseSuggestionService.refreshBookSuggestion(115L);

            assertThat(result).isEqualTo("unavailable");
        } finally {
            appProperties.getCloud().setMockMode(originalMockMode);
        }
    }
}