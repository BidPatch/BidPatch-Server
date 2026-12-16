package com.bidpatch.server.analysis.service;

import com.bidpatch.server.analysis.client.FastApiAnalysisClient;
import com.bidpatch.server.analysis.client.FastApiClientException;
import com.bidpatch.server.analysis.client.FastApiClientException.Kind;
import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AcceptedAnalysisResponse;
import com.bidpatch.server.analysis.dto.AnalysisStatusResponse;
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisValidationException;
import com.bidpatch.server.shared.domain.FailureDetails;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class AnalysisAttemptWorker {

	static final int MAX_ATTEMPTS = 3;
	static final Duration INITIAL_POLL_DELAY = Duration.ofSeconds(5);
	static final Duration MAX_POLL_DELAY = Duration.ofSeconds(30);
	static final Duration NOT_FOUND_RETRY_DELAY = Duration.ofSeconds(5);
	static final Duration LEASE_DURATION = Duration.ofSeconds(60);
	static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);
	static final Duration SECOND_RETRY_DELAY = Duration.ofSeconds(60);

	private static final List<AnalysisAttempt.Status> ACTIVE_STATUSES = List.of(
			AnalysisAttempt.Status.QUEUED,
			AnalysisAttempt.Status.POLLING
	);
	private static final FailureDetails EXPIRED_FAILURE = new FailureDetails(
			"ANALYSIS_ATTEMPT_EXPIRED",
			"분석 시도 제한 시간이 만료되었습니다.",
			true
	);
	private static final FailureDetails NOT_FOUND_FAILURE = new FailureDetails(
			"ANALYSIS_NOT_FOUND",
			"AI 분석 작업을 찾을 수 없습니다.",
			true
	);

	private final AnalysisAttemptRepository analysisAttemptRepository;
	private final ChecklistRepository checklistRepository;
	private final ChecklistAnalysisService checklistAnalysisService;
	private final FastApiAnalysisClient fastApiAnalysisClient;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;

	@Autowired
	public AnalysisAttemptWorker(
			AnalysisAttemptRepository analysisAttemptRepository,
			ChecklistRepository checklistRepository,
			ChecklistAnalysisService checklistAnalysisService,
			FastApiAnalysisClient fastApiAnalysisClient,
			PlatformTransactionManager transactionManager
	) {
		this(
				analysisAttemptRepository,
				checklistRepository,
				checklistAnalysisService,
				fastApiAnalysisClient,
				transactionManager,
				Clock.systemUTC()
		);
	}

	AnalysisAttemptWorker(
			AnalysisAttemptRepository analysisAttemptRepository,
			ChecklistRepository checklistRepository,
			ChecklistAnalysisService checklistAnalysisService,
			FastApiAnalysisClient fastApiAnalysisClient,
			PlatformTransactionManager transactionManager,
			Clock clock
	) {
		this.analysisAttemptRepository = analysisAttemptRepository;
		this.checklistRepository = checklistRepository;
		this.checklistAnalysisService = checklistAnalysisService;
		this.fastApiAnalysisClient = fastApiAnalysisClient;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${bidpatch.analysis.poll-delay-ms:2000}",
			initialDelayString = "${bidpatch.analysis.poll-delay-ms:2000}")
	public void processNext() {
		if (!fastApiAnalysisClient.isConfigured()) {
			return;
		}
		ClaimedAttempt claim = transactionTemplate.execute(status -> claimNext());
		if (claim == null) {
			return;
		}
		ExternalOutcome outcome = executeExternalCall(claim);
		transactionTemplate.executeWithoutResult(status -> applyOutcome(claim, outcome));
	}

	private ClaimedAttempt claimNext() {
		Instant now = clock.instant();
		List<Long> dueIds = analysisAttemptRepository.findDueChecklistIds(ACTIVE_STATUSES, now, PageRequest.of(0, 1));
		if (dueIds.isEmpty()) {
			return null;
		}
		AnalysisAttempt attempt = analysisAttemptRepository.findByIdForUpdate(dueIds.getFirst()).orElse(null);
		if (attempt == null || attempt.isTerminal() || attempt.getNextRunAt() == null || attempt.getNextRunAt().isAfter(now)) {
			return null;
		}
		if (attempt.getChecklistId() == null) {
			// Revision and document review orchestration will be wired in follow-up PRs.
			return null;
		}

		Checklist checklist = checklistRepository.findByIdForUpdate(attempt.getChecklistId()).orElse(null);
		if (checklist == null) {
			attempt.markFailed(new FailureDetails("ANALYSIS_TARGET_MISSING", "체크리스트 대상을 찾을 수 없습니다.", false));
			return null;
		}
		if (checklist.getStatus() == Checklist.Status.READY) {
			attempt.markSucceeded();
			return null;
		}
		if (!now.isBefore(attempt.getExpiresAt())) {
			failAttemptAndMaybeRetry(attempt, checklist, EXPIRED_FAILURE, now);
			return null;
		}

		attempt.leaseUntil(now.plus(LEASE_DURATION));
		Action action = attempt.getAnalysisId() == null ? Action.SUBMIT : Action.POLL;
		return new ClaimedAttempt(
				attempt.getId(),
				checklist.getId(),
				checklist.getNoticeVersion().getId(),
				attempt.getAttemptNumber(),
				attempt.getIdempotencyKey(),
				attempt.getAnalysisId(),
				action
		);
	}

	private ExternalOutcome executeExternalCall(ClaimedAttempt claim) {
		try {
			if (claim.action() == Action.SUBMIT) {
				AcceptedAnalysisResponse accepted = fastApiAnalysisClient.submitInitialChecklist(
						claim.noticeVersionId(), claim.idempotencyKey());
				return ExternalOutcome.submitted(accepted);
			}
			AnalysisStatusResponse statusResponse = fastApiAnalysisClient.getAnalysis(claim.analysisId());
			return ExternalOutcome.polled(statusResponse);
		} catch (FastApiClientException exception) {
			return ExternalOutcome.clientError(exception);
		}
	}

	private void applyOutcome(ClaimedAttempt claim, ExternalOutcome outcome) {
		Instant now = clock.instant();
		AnalysisAttempt attempt = analysisAttemptRepository.findByIdForUpdate(claim.attemptId()).orElse(null);
		if (attempt == null || attempt.isTerminal()) {
			return;
		}
		Checklist checklist = checklistRepository.findByIdForUpdate(claim.checklistId()).orElse(null);
		if (checklist == null || checklist.getStatus() == Checklist.Status.READY) {
			return;
		}
		AnalysisAttempt latest = analysisAttemptRepository
				.findFirstByChecklistIdOrderByAttemptNumberDesc(checklist.getId())
				.orElse(null);
		if (latest != null && latest.getAttemptNumber() > attempt.getAttemptNumber()) {
			return;
		}

		if (claim.action() == Action.SUBMIT) {
			applySubmitOutcome(attempt, checklist, outcome, now);
		} else {
			applyPollOutcome(attempt, checklist, outcome, now);
		}
	}

	private void applySubmitOutcome(
			AnalysisAttempt attempt,
			Checklist checklist,
			ExternalOutcome outcome,
			Instant now
	) {
		if (outcome.accepted() != null) {
			Instant firstPoll = clampToExpiry(now.plus(INITIAL_POLL_DELAY), attempt.getExpiresAt());
			attempt.markSubmitted(outcome.accepted().analysisId(), firstPoll);
			checklist.markRunning(now);
			return;
		}
		FastApiClientException error = outcome.error();
		if (error.kind() == Kind.TRANSIENT && now.isBefore(attempt.getExpiresAt())) {
			Instant retryAt = clampToExpiry(now.plus(backoffDelay(attempt.getPollCount())), attempt.getExpiresAt());
			attempt.scheduleBackoff(retryAt);
			return;
		}
		FailureDetails failure = error.kind() == Kind.TRANSIENT ? EXPIRED_FAILURE : error.toFailureDetails();
		failAttemptAndMaybeRetry(attempt, checklist, failure, now);
	}

	private void applyPollOutcome(
			AnalysisAttempt attempt,
			Checklist checklist,
			ExternalOutcome outcome,
			Instant now
	) {
		if (outcome.error() != null) {
			FastApiClientException error = outcome.error();
			if (error.kind() == Kind.NOT_FOUND) {
				if (attempt.getNotFoundCount() == 0 && now.isBefore(attempt.getExpiresAt())) {
					Instant recheckAt = clampToExpiry(now.plus(NOT_FOUND_RETRY_DELAY), attempt.getExpiresAt());
					attempt.recordNotFound(recheckAt);
				} else {
					failAttemptAndMaybeRetry(attempt, checklist, NOT_FOUND_FAILURE, now);
				}
				return;
			}
			if (error.kind() == Kind.TRANSIENT && now.isBefore(attempt.getExpiresAt())) {
				Instant retryAt = clampToExpiry(now.plus(backoffDelay(attempt.getPollCount())), attempt.getExpiresAt());
				attempt.scheduleBackoff(retryAt);
				return;
			}
			FailureDetails failure = error.kind() == Kind.TRANSIENT ? EXPIRED_FAILURE : error.toFailureDetails();
			failAttemptAndMaybeRetry(attempt, checklist, failure, now);
			return;
		}

		AnalysisStatusResponse response = outcome.polled();
		String status = response.status();
		if ("QUEUED".equals(status) || "RUNNING".equals(status)) {
			if (!now.isBefore(attempt.getExpiresAt())) {
				failAttemptAndMaybeRetry(attempt, checklist, EXPIRED_FAILURE, now);
				return;
			}
			if ("RUNNING".equals(status)) {
				checklist.markRunning(now);
			}
			Instant nextPoll = clampToExpiry(now.plus(backoffDelay(attempt.getPollCount())), attempt.getExpiresAt());
			attempt.scheduleNextPoll(nextPoll);
			return;
		}
		if ("FAILED".equals(status)) {
			failAttemptAndMaybeRetry(attempt, checklist, response.failure(), now);
			return;
		}
		if ("SUCCEEDED".equals(status)) {
			applySucceededChecklist(attempt, checklist, response, now);
		}
	}

	private void applySucceededChecklist(
			AnalysisAttempt attempt,
			Checklist checklist,
			AnalysisStatusResponse response,
			Instant now
	) {
		if (!"INITIAL_CHECKLIST".equals(response.type())) {
			FailureDetails mismatch = new FailureDetails("ANALYSIS_RESULT_INVALID",
					"분석 결과 유형이 INITIAL_CHECKLIST가 아닙니다.", false);
			failAttemptAndMaybeRetry(attempt, checklist, mismatch, now);
			return;
		}
		try {
			InitialChecklistAnalysisResult parsed = fastApiAnalysisClient.parseInitialChecklistResult(response.result());
			checklistAnalysisService.applyInitialChecklistResult(checklist, parsed, now);
			attempt.markSucceeded();
		} catch (FastApiClientException exception) {
			failAttemptAndMaybeRetry(attempt, checklist, exception.toFailureDetails(), now);
		} catch (ChecklistAnalysisValidationException exception) {
			FailureDetails invalid = new FailureDetails("ANALYSIS_RESULT_INVALID", exception.getMessage(), false);
			failAttemptAndMaybeRetry(attempt, checklist, invalid, now);
		}
	}

	private void failAttemptAndMaybeRetry(
			AnalysisAttempt attempt,
			Checklist checklist,
			FailureDetails failure,
			Instant now
	) {
		attempt.markFailed(failure);
		if (failure.retryable() && attempt.getAttemptNumber() < MAX_ATTEMPTS) {
			int nextNumber = attempt.getAttemptNumber() + 1;
			Duration retryDelay = nextNumber == 2 ? FIRST_RETRY_DELAY : SECOND_RETRY_DELAY;
			Instant nextRun = now.plus(retryDelay);
			AnalysisAttempt retry = AnalysisAttempt.queuedForChecklist(
					checklist.getId(),
					checklist.getNoticeVersion().getId(),
					nextNumber,
					now,
					nextRun,
					nextRun.plus(ChecklistAnalysisService.ATTEMPT_TIMEOUT)
			);
			analysisAttemptRepository.save(retry);
			checklist.requeue(now);
		} else {
			checklist.markFailed(failure, now);
		}
	}

	static Duration backoffDelay(int pollCount) {
		int clampedShift = Math.min(Math.max(pollCount, 0), 3);
		long seconds = INITIAL_POLL_DELAY.toSeconds() * (1L << clampedShift);
		return Duration.ofSeconds(Math.min(seconds, MAX_POLL_DELAY.toSeconds()));
	}

	private static Instant clampToExpiry(Instant candidate, Instant expiresAt) {
		return candidate.isAfter(expiresAt) ? expiresAt : candidate;
	}

	private enum Action {
		SUBMIT, POLL
	}

	private record ClaimedAttempt(
			Long attemptId,
			Long checklistId,
			Long noticeVersionId,
			int attemptNumber,
			String idempotencyKey,
			String analysisId,
			Action action
	) {
	}

	private record ExternalOutcome(
			AcceptedAnalysisResponse accepted,
			AnalysisStatusResponse polled,
			FastApiClientException error
	) {
		static ExternalOutcome submitted(AcceptedAnalysisResponse accepted) {
			return new ExternalOutcome(accepted, null, null);
		}

		static ExternalOutcome polled(AnalysisStatusResponse polled) {
			return new ExternalOutcome(null, polled, null);
		}

		static ExternalOutcome clientError(FastApiClientException error) {
			return new ExternalOutcome(null, null, error);
		}
	}
}
