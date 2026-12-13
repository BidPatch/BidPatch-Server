package com.bidpatch.server.analysis.service;

import com.bidpatch.server.analysis.client.ReviewAgentClient;
import com.bidpatch.server.analysis.client.ReviewAgentException;
import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse;
import com.bidpatch.server.analysis.repository.ReviewAnalysisStore;
import com.bidpatch.server.analysis.repository.ReviewAnalysisStore.Attempt;
import com.bidpatch.server.shared.domain.FailureDetails;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "bidpatch.agent.worker-enabled", havingValue = "true")
public class ReviewAnalysisWorker {

	private static final FailureDetails EXPIRED = new FailureDetails(
			"ANALYSIS_EXPIRED", "정해진 시간 안에 서류 검토를 마치지 못했습니다.", true);
	private final ReviewAgentClient agent;
	private final ReviewAnalysisStore store;
	private final Duration pollInterval;
	private volatile boolean ready;

	public ReviewAnalysisWorker(ReviewAgentClient agent, ReviewAnalysisStore store,
			@Value("${bidpatch.agent.poll-interval:2s}") Duration pollInterval) {
		if (pollInterval.isNegative() || pollInterval.isZero()) {
			throw new IllegalArgumentException("bidpatch.agent.poll-interval must be positive");
		}
		this.agent = agent;
		this.store = store;
		this.pollInterval = pollInterval;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void allowScheduledRuns() {
		ready = true;
	}

	@Scheduled(fixedDelayString = "${bidpatch.agent.worker-interval:1000}")
	public void processScheduled() {
		if (ready) {
			processDue();
		}
	}

	public void processDue() {
		for (Attempt attempt : store.due(Instant.now())) {
			process(attempt);
		}
	}

	private void process(Attempt attempt) {
		Instant now = Instant.now();
		if (!now.isBefore(attempt.expiresAt())) {
			store.fail(attempt, EXPIRED, now);
			return;
		}
		try {
			if (attempt.status() == AnalysisAttempt.Status.QUEUED) {
				ReviewAnalysisResponse.Accepted receipt = agent.submit(attempt.reviewId().toString(), attempt.idempotencyKey());
				now = Instant.now();
				if (now.isBefore(attempt.expiresAt())) {
					store.accepted(attempt, receipt.analysisId(), now, nextPoll(attempt, now));
				} else {
					store.fail(attempt, EXPIRED, now);
				}
				return;
			}
			ReviewAnalysisResponse.StatusResponse status = agent.poll(attempt.analysisId());
			now = Instant.now();
			if (!now.isBefore(attempt.expiresAt())) {
				store.fail(attempt, EXPIRED, now);
				return;
			}
			switch (status.status()) {
				case QUEUED, RUNNING -> store.reschedule(attempt, nextPoll(attempt, now));
				case SUCCEEDED -> store.complete(attempt, status.result(), now);
				case FAILED -> store.fail(attempt, new FailureDetails(status.failure().code(),
						status.failure().detail(), status.failure().retryable()), now);
			}
		} catch (ReviewAgentException ex) {
			now = Instant.now();
			if (ex.retryable() && now.isBefore(attempt.expiresAt())) {
				store.reschedule(attempt, nextPoll(attempt, now));
			} else {
				store.fail(attempt, new FailureDetails(ex.code(), ex.getMessage(), ex.retryable()), now);
			}
		}
	}

	private Instant nextPoll(Attempt attempt, Instant now) {
		Instant next = now.plus(pollInterval);
		return next.isBefore(attempt.expiresAt()) ? next : attempt.expiresAt();
	}
}
