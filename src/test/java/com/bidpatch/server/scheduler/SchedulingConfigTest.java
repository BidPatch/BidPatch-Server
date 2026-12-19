package com.bidpatch.server.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.bidpatch.server.analysis.service.AnalysisAttemptWorker;
import com.bidpatch.server.mail.outbox.EmailOutboxWorker;
import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService;
import com.bidpatch.server.notification.deadline.DeadlineReminderService;
import com.bidpatch.server.tracking.imports.service.NoticeImportWorker;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

class SchedulingConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(SchedulingConfig.class, AnalysisScheduler.class, NoticeImportScheduler.class,
					NoticeRevisionScheduler.class, DeadlineReminderScheduler.class, EmailOutboxScheduler.class)
			.withBean(AnalysisAttemptWorker.class, () -> mock(AnalysisAttemptWorker.class))
			.withBean(NoticeImportWorker.class, () -> mock(NoticeImportWorker.class))
			.withBean(NoticeRevisionMonitorService.class, () -> mock(NoticeRevisionMonitorService.class))
			.withBean(DeadlineReminderService.class, () -> mock(DeadlineReminderService.class))
			.withBean(EmailOutboxWorker.class, () -> mock(EmailOutboxWorker.class));

	@Test
	void registersEveryPeriodicJobByDefault() {
		runner.run(context -> {
			List<String> tasks = context.getBean(ScheduledTaskHolder.class).getScheduledTasks().stream()
					.map(ScheduledTask::toString).toList();
			assertThat(tasks).hasSize(6);
			assertThat(tasks).anyMatch(task -> task.contains("AnalysisScheduler.processNextAttempt"))
					.anyMatch(task -> task.contains("NoticeImportScheduler.processNextImport"))
					.anyMatch(task -> task.contains("NoticeRevisionScheduler.checkTrackedNotices"))
					.anyMatch(task -> task.contains("DeadlineReminderScheduler.remindDueDeadlines"))
					.anyMatch(task -> task.contains("EmailOutboxScheduler.sendDueEmails"))
					.anyMatch(task -> task.contains("EmailOutboxScheduler.cleanUpFinishedEmails"));
		});
	}

	@Test
	void oneSwitchTurnsOffEveryPeriodicJob() {
		runner.withPropertyValues("bidpatch.scheduling.enabled=false")
				.run(context -> assertThat(context).doesNotHaveBean(ScheduledTaskHolder.class));
	}
}
