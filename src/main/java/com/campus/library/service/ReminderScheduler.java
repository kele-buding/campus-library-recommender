package com.campus.library.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ReminderScheduler {

    private static final Logger log =
            LoggerFactory.getLogger(ReminderScheduler.class);

    private final ReminderService reminderService;

    public ReminderScheduler(ReminderService reminderService) {
        this.reminderService = reminderService;
    }

    /**
     * 每天凌晨 00:10 自动生成逾期提醒
     */
    @Scheduled(cron = "0 10 0 * * *", zone = "Asia/Shanghai")
    public void generateDailyOverdueReminders() {
        try {
            int acceptedCount = reminderService.generateOverdueReminders();
            log.info("每日逾期提醒任务完成，本次处理提醒数量：{}", acceptedCount);
        } catch (Exception e) {
            log.error("每日逾期提醒任务执行失败", e);
        }
    }
}