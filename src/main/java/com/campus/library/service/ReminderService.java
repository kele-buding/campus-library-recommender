package com.campus.library.service;

import com.campus.library.config.AppProperties;
import com.campus.library.entity.Loan;
import com.campus.library.exception.ApiException;
import com.campus.library.mapper.LoanMapper;
import com.campus.library.mapper.ReminderMapper;
import com.campus.library.service.ClockService.ClockSnapshot;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReminderService {

    static final int REMINDER_WINDOW_DAYS = 3;
    private static final int LOCK_BATCH_SIZE = 500;

    public record Candidate(@JsonProperty("loan_id") Long loanId, @JsonProperty("due_on") LocalDate dueOn) {}

    public record Candidates(LocalDate today, @JsonProperty("clock_version") long clockVersion,
                             List<Candidate> candidates) {}

    public record Marks(LocalDate today, @JsonProperty("clock_version") Long clockVersion,
                        @JsonProperty("due_loan_ids") List<Long> dueLoanIds) {}

    public record Result(@JsonProperty(value = "accepted_count", required = true) int acceptedCount) {}

    private final ClockService clockService;
    private final LoanMapper loans;
    private final ReminderMapper reminders;
    private final TransactionTemplate transactions;
    private final AppProperties properties;
    private final FunctionGraphClient functionGraph;
    private final CloudInvocationBudget budget;

    public ReminderService(ClockService clockService, LoanMapper loans, ReminderMapper reminders,
                           TransactionTemplate transactions, AppProperties properties, FunctionGraphClient functionGraph,
                           CloudInvocationBudget budget) {
        this.clockService = clockService;
        this.loans = loans;
        this.reminders = reminders;
        this.transactions = transactions;
        this.properties = properties;
        this.functionGraph = functionGraph;
        this.budget = budget;
    }

    public Candidates callbackCandidates(String source) {
        switch (source) {
            case "timer" -> {
                if (!budget.reserve()) {
                    throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "CLOUD_BUDGET_EXHAUSTED", "云调用额度已用完");
                }
            }
            case "manual" -> { /* 手动调用已在发起云请求前计入额度。 */ }
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "未知的提醒触发来源");
        }
        return readCandidates();
    }

    public Result triggerManual() {
        if (properties.getCloud().isMockMode()) {
            Candidates snapshot = readCandidates();
            LocalDate deadline = snapshot.today().plusDays(REMINDER_WINDOW_DAYS);
            List<Long> due = snapshot.candidates().stream()
                    .filter(candidate -> !candidate.dueOn().isAfter(deadline))
                    .map(Candidate::loanId)
                    .toList();
            return applyMarks(new Marks(snapshot.today(), snapshot.clockVersion(), due));
        }
        try {
            return functionGraph.invoke("remind", Map.of("source", "manual"), Result.class);
        } catch (TimeoutException e) {
            throw new ApiException(HttpStatus.GATEWAY_TIMEOUT, "REMINDER_TIMEOUT", "云端提醒调用超时，请稍后重试");
        } catch (IOException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "REMINDER_UNAVAILABLE", "云端提醒暂不可用");
        }
    }

    public Result applyMarks(Marks marks) {
        if (marks.today() == null || marks.clockVersion() == null || marks.clockVersion() < 1 || marks.dueLoanIds() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "缺少业务日期、版本或借阅列表");
        }
        TreeSet<Long> requested = new TreeSet<>();
        for (Long loanId : marks.dueLoanIds()) {
            if (loanId == null || loanId < 1) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "借阅编号须为正整数");
            }
            requested.add(loanId);
        }
        return transactions.execute(status -> applyCurrentBatch(marks, new ArrayList<>(requested)));
    }

    private Candidates readCandidates() {
        ClockSnapshot clock = clockService.readClock();
        List<Candidate> candidates = loans.selectReminderCandidates().stream()
                .map(loan -> new Candidate(loan.getLoanId(), loan.getDueOn()))
                .toList();
        return new Candidates(clock.today(), clock.clockVersion(), candidates);
    }

    private Result applyCurrentBatch(Marks marks, List<Long> requested) {
        // 时钟锁序列化回写，并防止校验后切换模拟日期。借阅行锁确保未归还状态保持到提交。
        ClockSnapshot clock = clockService.lockClock();
        if (!clock.today().equals(marks.today()) || clock.clockVersion() != marks.clockVersion()) {
            throw new ApiException(HttpStatus.CONFLICT, "STALE_CLOCK", "业务日期或版本已变化，请重新获取提醒候选");
        }
        LocalDate deadline = clock.today().plusDays(REMINDER_WINDOW_DAYS);
        int accepted = 0;
        for (int start = 0; start < requested.size(); start += LOCK_BATCH_SIZE) {
            List<Long> batch = requested.subList(start, Math.min(start + LOCK_BATCH_SIZE, requested.size()));
            List<Long> eligible = loans.selectReminderLoansForUpdate(batch).stream()
                    .filter(loan -> loan.getReturnedOn() == null && !loan.getDueOn().isAfter(deadline))
                    .map(Loan::getLoanId)
                    .toList();
            if (!eligible.isEmpty()) {
                reminders.insertMissing(eligible, clock.today(), clock.clockVersion());
                reminders.updateChanged(eligible, clock.today(), clock.clockVersion());
                accepted += eligible.size();
            }
        }
        return new Result(accepted);
    }
}
