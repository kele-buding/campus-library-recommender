package com.campus.library.service;

import com.campus.library.entity.ClockSetting;
import com.campus.library.entity.Loan;
import com.campus.library.entity.Reminder;
import com.campus.library.mapper.LoanMapper;
import com.campus.library.mapper.ReminderMapper;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReminderService {

    private final LoanMapper loanMapper;
    private final ReminderMapper reminderMapper;
    private final SimulationClockService simulationClockService;

    public ReminderService(
            LoanMapper loanMapper,
            ReminderMapper reminderMapper,
            SimulationClockService simulationClockService) {
        this.loanMapper = loanMapper;
        this.reminderMapper = reminderMapper;
        this.simulationClockService = simulationClockService;
    }

    /**
     * 第一阶段：获取提醒候选记录。
     */
    public CandidateResult getCandidates() {
        ClockSetting clock = simulationClockService.getCurrentClock();

        if (clock == null || clock.getSimDate() == null) {
            throw new IllegalStateException("模拟时钟尚未初始化");
        }

        if (clock.getClockVersion() == null) {
            throw new IllegalStateException("模拟时钟版本尚未初始化");
        }

        LocalDate today = clock.getSimDate();

        List<Loan> loans = loanMapper.selectReminderCandidates(
                today.plusDays(3)
        );

        List<Long> loanIds = loans.stream()
                .map(Loan::getLoanId)
                .toList();

        return new CandidateResult(
                today,
                clock.getClockVersion(),
                loanIds
        );
    }

    /**
     * 第二阶段：校验日期和版本，并应用提醒标记。
     */
    @Transactional
    public int applyMarks(
            LocalDate today,
            Long clockVersion,
            List<Long> dueLoanIds) {

        if (today == null || clockVersion == null || dueLoanIds == null) {
            throw new IllegalArgumentException("提醒参数不能为空");
        }

        // 先锁定模拟时钟，防止执行过程中日期或版本被修改。
        ClockSetting currentClock =
                simulationClockServiceClockForUpdate();

        if (currentClock == null
                || !today.equals(currentClock.getSimDate())
                || !clockVersion.equals(currentClock.getClockVersion())) {
            throw new IllegalStateException(
                    "模拟时钟已发生变化，请重新获取候选记录"
            );
        }

        int acceptedCount = 0;

        for (Long loanId : dueLoanIds) {
            if (loanId == null) {
                continue;
            }

            // 锁定借阅记录，重新检查是否仍未归还。
            Loan loan = loanMapper.selectByIdForUpdate(loanId);

            if (loan == null || loan.getReturnedOn() != null) {
                continue;
            }

            // 只允许处理当前提醒范围内的记录。
            if (loan.getDueOn() == null
                    || loan.getDueOn().isAfter(today.plusDays(3))) {
                continue;
            }

            Reminder reminder = reminderMapper.selectById(loanId);

            if (reminder == null) {
                reminder = new Reminder();
                reminder.setLoanId(loanId);
                reminder.setMarkedOn(today);
                reminder.setClockVersion(clockVersion);
                reminderMapper.insert(reminder);
            } else {
                // 已有提醒时更新日期和版本，保持幂等。
                reminder.setMarkedOn(today);
                reminder.setClockVersion(clockVersion);
                reminderMapper.updateById(reminder);
            }

            acceptedCount++;
        }

        return acceptedCount;
    }

    /**
     * 协调获取候选记录和应用提醒标记。
     * 供定时任务和管理员手动触发使用。
     */
    public int generateOverdueReminders() {
        CandidateResult candidates = getCandidates();

        return applyMarks(
                candidates.today(),
                candidates.clockVersion(),
                candidates.dueLoanIds()
        );
    }

    /**
     * 获取当前模拟时钟并加行锁。
     */
    private ClockSetting simulationClockServiceClockForUpdate() {
        return simulationClockService.getClockForUpdate();
    }

    /**
     * 候选记录结果。
     */
    public record CandidateResult(
            LocalDate today,
            Long clockVersion,
            List<Long> dueLoanIds) {
    }
}