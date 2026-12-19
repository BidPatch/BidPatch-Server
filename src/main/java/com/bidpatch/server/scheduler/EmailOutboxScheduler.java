package com.bidpatch.server.scheduler;

import com.bidpatch.server.mail.outbox.EmailOutboxWorker;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends queued emails and deletes finished outbox rows. */
@Component
class EmailOutboxScheduler {

	private final EmailOutboxWorker emailOutboxWorker;

	EmailOutboxScheduler(EmailOutboxWorker emailOutboxWorker) {
		this.emailOutboxWorker = emailOutboxWorker;
	}

	@Scheduled(fixedDelayString = "${bidpatch.mail.outbox.poll-delay-ms:5000}",
			initialDelayString = "${bidpatch.mail.outbox.poll-delay-ms:5000}")
	void sendDueEmails() {
		emailOutboxWorker.poll();
	}

	@Scheduled(cron = "${bidpatch.mail.outbox.cleanup-cron:0 30 4 * * *}", zone = "Asia/Seoul")
	void cleanUpFinishedEmails() {
		emailOutboxWorker.cleanupScheduled();
	}
}
