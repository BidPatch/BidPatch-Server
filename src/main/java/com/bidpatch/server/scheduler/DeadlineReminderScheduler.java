package com.bidpatch.server.scheduler;

import com.bidpatch.server.notification.deadline.DeadlineReminderService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Creates reminders for bid and checklist deadlines due within 24 hours. */
@Component
class DeadlineReminderScheduler {

	private final DeadlineReminderService deadlineReminderService;

	DeadlineReminderScheduler(DeadlineReminderService deadlineReminderService) {
		this.deadlineReminderService = deadlineReminderService;
	}

	@Scheduled(cron = "${bidpatch.deadline-reminder.cron:0 10 * * * *}", zone = "Asia/Seoul")
	void remindDueDeadlines() {
		deadlineReminderService.runHourly();
	}
}
