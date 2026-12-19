package com.bidpatch.server.scheduler;

import com.bidpatch.server.analysis.service.AnalysisAttemptWorker;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends queued AI analysis attempts to FastAPI and polls running ones. */
@Component
class AnalysisScheduler {

	private final AnalysisAttemptWorker analysisAttemptWorker;

	AnalysisScheduler(AnalysisAttemptWorker analysisAttemptWorker) {
		this.analysisAttemptWorker = analysisAttemptWorker;
	}

	@Scheduled(fixedDelayString = "${bidpatch.analysis.poll-delay-ms:2000}",
			initialDelayString = "${bidpatch.analysis.poll-delay-ms:2000}")
	void processNextAttempt() {
		analysisAttemptWorker.processNext();
	}
}
