package com.bidpatch.server.scheduler;

import com.bidpatch.server.tracking.imports.service.NoticeImportWorker;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Processes queued notice imports: tracking registration and original collection. */
@Component
class NoticeImportScheduler {

	private final NoticeImportWorker noticeImportWorker;

	NoticeImportScheduler(NoticeImportWorker noticeImportWorker) {
		this.noticeImportWorker = noticeImportWorker;
	}

	@Scheduled(fixedDelayString = "${bidpatch.import.poll-delay-ms:2000}",
			initialDelayString = "${bidpatch.import.poll-delay-ms:2000}")
	void processNextImport() {
		noticeImportWorker.processNext();
	}
}
