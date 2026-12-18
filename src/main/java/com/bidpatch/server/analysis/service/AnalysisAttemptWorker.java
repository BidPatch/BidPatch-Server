package com.bidpatch.server.analysis.service;

import com.bidpatch.server.analysis.client.FastApiAnalysisClient;
import com.bidpatch.server.analysis.client.FastApiClientException;
import com.bidpatch.server.analysis.client.FastApiClientException.Kind;
import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AcceptedAnalysisResponse;
import com.bidpatch.server.analysis.dto.AnalysisStatusResponse;
import com.bidpatch.server.analysis.dto.DocumentReviewAnalysisResult;
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import com.bidpatch.server.analysis.dto.RevisionAnalysisResult;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.change.service.RevisionAnalysisService;
import com.bidpatch.server.notice.change.service.RevisionAnalysisValidationException;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisValidationException;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
import com.bidpatch.server.submission.review.service.ReviewAnalysisValidationException;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@Component
public class AnalysisAttemptWorker {

	private static final Logger log = LoggerFactory.getLogger(AnalysisAttemptWorker.class);

	static final int MAX_ATTEMPTS = 3;
	static final Duration INITIAL_POLL_DELAY = Duration.ofSeconds(5);
	static final Duration MAX_POLL_DELAY = Duration.ofSeconds(30);
	static final Duration NOT_FOUND_RETRY_DELAY = Duration.ofSeconds(5);
	static final Duration DEFER_PREVIOUS_CHECKLIST_DELAY = Duration.ofSeconds(15);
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
	private final NoticeChangeRepository noticeChangeRepository;
	private final RevisionAnalysisService revisionAnalysisService;
	private final ReviewRepository reviewRepository;
	private final ReviewAnalysisService reviewAnalysisService;
	private final TrackedNoticeRepository trackedNoticeRepository;
	private final FastApiAnalysisClient fastApiAnalysisClient;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;

	@Autowired
	public AnalysisAttemptWorker(
			AnalysisAttemptRepository analysisAttemptRepository,
			ChecklistRepository checklistRepository,
			ChecklistAnalysisService checklistAnalysisService,
			NoticeChangeRepository noticeChangeRepository,
			RevisionAnalysisService revisionAnalysisService,
			ReviewRepository reviewRepository,
			ReviewAnalysisService reviewAnalysisService,
			TrackedNoticeRepository trackedNoticeRepository,
			FastApiAnalysisClient fastApiAnalysisClient,
			PlatformTransactionManager transactionManager
	) {
		this(
				analysisAttemptRepository,
				checklistRepository,
				checklistAnalysisService,
				noticeChangeRepository,
				revisionAnalysisService,
				reviewRepository,
				reviewAnalysisService,
				trackedNoticeRepository,
				fastApiAnalysisClient,
				transactionManager,
				Clock.systemUTC()
		);
	}

	AnalysisAttemptWorker(
			AnalysisAttemptRepository analysisAttemptRepository,
			ChecklistRepository checklistRepository,
			ChecklistAnalysisService checklistAnalysisService,
			NoticeChangeRepository noticeChangeRepository,
			RevisionAnalysisService revisionAnalysisService,
			ReviewRepository reviewRepository,
			ReviewAnalysisService reviewAnalysisService,
			TrackedNoticeRepository trackedNoticeRepository,
			FastApiAnalysisClient fastApiAnalysisClient,
			PlatformTransactionManager transactionManager,
			Clock clock
	) {
		this.analysisAttemptRepository = analysisAttemptRepository;
		this.checklistRepository = checklistRepository;
		this.checklistAnalysisService = checklistAnalysisService;
		this.noticeChangeRepository = noticeChangeRepository;
		this.revisionAnalysisService = revisionAnalysisService;
		this.reviewRepository = reviewRepository;
		this.reviewAnalysisService = reviewAnalysisService;
		this.trackedNoticeRepository = trackedNoticeRepository;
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
		RevisionCompletedEvent completedRevision = transactionTemplate.execute(status -> applyOutcome(claim, outcome));
		if (completedRevision != null) {
			enqueueReviewsAfterRevision(completedRevision);
		}
	}

	private ClaimedAttempt claimNext() {
		Instant now = clock.instant();
		List<Long> dueIds = analysisAttemptRepository.findDueAttemptIds(ACTIVE_STATUSES, now, PageRequest.of(0, 1));
		if (dueIds.isEmpty()) {
			return null;
		}
		AnalysisAttempt attempt = analysisAttemptRepository.findByIdForUpdate(dueIds.getFirst()).orElse(null);
		if (attempt == null || attempt.isTerminal() || attempt.getNextRunAt() == null || attempt.getNextRunAt().isAfter(now)) {
			return null;
		}

		TargetKind targetKind;
		Long targetId;
		if (attempt.getChecklistId() != null) {
			targetKind = TargetKind.INITIAL_CHECKLIST;
			targetId = attempt.getChecklistId();
		} else if (attempt.getNoticeChangeId() != null) {
			targetKind = TargetKind.REVISION;
			targetId = attempt.getNoticeChangeId();
		} else if (attempt.getReviewId() != null) {
			targetKind = TargetKind.DOCUMENT_REVIEW;
			targetId = attempt.getReviewId();
		} else {
			return null;
		}

		TargetHandle target = lockTarget(targetKind, targetId);
		if (target == null) {
			attempt.markFailed(new FailureDetails("ANALYSIS_TARGET_MISSING", "분석 대상을 찾을 수 없습니다.", false));
			return null;
		}
		if (target.isReady()) {
			attempt.markSucceeded();
			return null;
		}
		if (!now.isBefore(attempt.getExpiresAt())) {
			failAttemptAndMaybeRetry(attempt, target, EXPIRED_FAILURE, now);
			return null;
		}

		Action action = attempt.getAnalysisId() == null ? Action.SUBMIT : Action.POLL;
		if (action == Action.SUBMIT && target.shouldDeferSubmission()) {
			attempt.leaseUntil(clampToExpiry(now.plus(DEFER_PREVIOUS_CHECKLIST_DELAY), attempt.getExpiresAt()));
			return null;
		}

		attempt.leaseUntil(now.plus(LEASE_DURATION));
		return new ClaimedAttempt(
				attempt.getId(),
				targetKind,
				targetId,
				target.submitPrimaryId(),
				target.submitSecondaryId(),
				attempt.getAttemptNumber(),
				attempt.getIdempotencyKey(),
				attempt.getAnalysisId(),
				action
		);
	}

	private ExternalOutcome executeExternalCall(ClaimedAttempt claim) {
		try {
			if (claim.action() == Action.SUBMIT) {
				AcceptedAnalysisResponse accepted = switch (claim.targetKind()) {
					case INITIAL_CHECKLIST -> fastApiAnalysisClient.submitInitialChecklist(
							claim.submitPrimaryId(), claim.idempotencyKey());
					case REVISION -> fastApiAnalysisClient.submitRevision(
							claim.submitPrimaryId(), claim.submitSecondaryId(), claim.idempotencyKey());
					case DOCUMENT_REVIEW -> fastApiAnalysisClient.submitDocumentReview(
							claim.submitPrimaryId(), claim.idempotencyKey());
				};
				return ExternalOutcome.submitted(accepted);
			}
			AnalysisStatusResponse statusResponse = fastApiAnalysisClient.getAnalysis(claim.analysisId());
			return ExternalOutcome.polled(statusResponse);
		} catch (FastApiClientException exception) {
			return ExternalOutcome.clientError(exception);
		}
	}

	private RevisionCompletedEvent applyOutcome(ClaimedAttempt claim, ExternalOutcome outcome) {
		Instant now = clock.instant();
		AnalysisAttempt attempt = analysisAttemptRepository.findByIdForUpdate(claim.attemptId()).orElse(null);
		if (attempt == null || attempt.isTerminal()) {
			return null;
		}
		TargetHandle target = lockTarget(claim.targetKind(), claim.targetId());
		if (target == null || target.isReady()) {
			return null;
		}
		AnalysisAttempt latest = target.findLatestAttempt().orElse(null);
		if (latest != null && latest.getAttemptNumber() > attempt.getAttemptNumber()) {
			return null;
		}

		if (claim.action() == Action.SUBMIT) {
			applySubmitOutcome(attempt, target, outcome, now);
			return null;
		}
		return applyPollOutcome(attempt, target, outcome, now);
	}

	private void applySubmitOutcome(
			AnalysisAttempt attempt,
			TargetHandle target,
			ExternalOutcome outcome,
			Instant now
	) {
		if (outcome.accepted() != null) {
			Instant firstPoll = clampToExpiry(now.plus(INITIAL_POLL_DELAY), attempt.getExpiresAt());
			attempt.markSubmitted(outcome.accepted().analysisId(), firstPoll);
			target.markRunning(now);
			return;
		}
		FastApiClientException error = outcome.error();
		if (error.kind() == Kind.TRANSIENT && now.isBefore(attempt.getExpiresAt())) {
			Instant retryAt = clampToExpiry(now.plus(backoffDelay(attempt.getPollCount())), attempt.getExpiresAt());
			attempt.scheduleBackoff(retryAt);
			return;
		}
		FailureDetails failure = error.kind() == Kind.TRANSIENT ? EXPIRED_FAILURE : error.toFailureDetails();
		failAttemptAndMaybeRetry(attempt, target, failure, now);
	}

	private RevisionCompletedEvent applyPollOutcome(
			AnalysisAttempt attempt,
			TargetHandle target,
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
					failAttemptAndMaybeRetry(attempt, target, NOT_FOUND_FAILURE, now);
				}
				return null;
			}
			if (error.kind() == Kind.TRANSIENT && now.isBefore(attempt.getExpiresAt())) {
				Instant retryAt = clampToExpiry(now.plus(backoffDelay(attempt.getPollCount())), attempt.getExpiresAt());
				attempt.scheduleBackoff(retryAt);
				return null;
			}
			FailureDetails failure = error.kind() == Kind.TRANSIENT ? EXPIRED_FAILURE : error.toFailureDetails();
			failAttemptAndMaybeRetry(attempt, target, failure, now);
			return null;
		}

		AnalysisStatusResponse response = outcome.polled();
		String status = response.status();
		if ("QUEUED".equals(status) || "RUNNING".equals(status)) {
			if (!now.isBefore(attempt.getExpiresAt())) {
				failAttemptAndMaybeRetry(attempt, target, EXPIRED_FAILURE, now);
				return null;
			}
			if ("RUNNING".equals(status)) {
				target.markRunning(now);
			}
			Instant nextPoll = clampToExpiry(now.plus(backoffDelay(attempt.getPollCount())), attempt.getExpiresAt());
			attempt.scheduleNextPoll(nextPoll);
			return null;
		}
		if ("FAILED".equals(status)) {
			failAttemptAndMaybeRetry(attempt, target, response.failure(), now);
			return null;
		}
		if ("SUCCEEDED".equals(status)) {
			return applySucceededResult(attempt, target, response, now);
		}
		return null;
	}

	private RevisionCompletedEvent applySucceededResult(
			AnalysisAttempt attempt,
			TargetHandle target,
			AnalysisStatusResponse response,
			Instant now
	) {
		if (!target.expectedResultType().equals(response.type())) {
			FailureDetails mismatch = new FailureDetails(
					"ANALYSIS_RESULT_INVALID",
					"분석 결과 유형이 " + target.expectedResultType() + "가 아닙니다.",
					false
			);
			failAttemptAndMaybeRetry(attempt, target, mismatch, now);
			return null;
		}
		try {
			target.applyResult(response.result(), now);
			attempt.markSucceeded();
			return target.revisionCompletedEvent(now);
		} catch (FastApiClientException exception) {
			failAttemptAndMaybeRetry(attempt, target, exception.toFailureDetails(), now);
			return null;
		} catch (ChecklistAnalysisValidationException
				| RevisionAnalysisValidationException
				| ReviewAnalysisValidationException exception) {
			FailureDetails invalid = new FailureDetails("ANALYSIS_RESULT_INVALID", exception.getMessage(), false);
			failAttemptAndMaybeRetry(attempt, target, invalid, now);
			return null;
		}
	}

	private void enqueueReviewsAfterRevision(RevisionCompletedEvent event) {
		List<Long> activeTrackedNoticeIds = trackedNoticeRepository.findActiveIdsByNoticeId(event.noticeId());
		for (Long trackedNoticeId : activeTrackedNoticeIds) {
			try {
				reviewAnalysisService.enqueueReviewIfDocumentsExist(
						trackedNoticeId, event.checklistId(), event.completedAt());
			} catch (RuntimeException exception) {
				log.warn("정정 완료 후 자동 서류 검토 예약에 실패했습니다 (trackedNoticeId={}, checklistId={})",
						trackedNoticeId, event.checklistId(), exception);
			}
		}
	}

	private void failAttemptAndMaybeRetry(
			AnalysisAttempt attempt,
			TargetHandle target,
			FailureDetails failure,
			Instant now
	) {
		attempt.markFailed(failure);
		if (failure.retryable() && attempt.getAttemptNumber() < MAX_ATTEMPTS) {
			int nextNumber = attempt.getAttemptNumber() + 1;
			Duration retryDelay = nextNumber == 2 ? FIRST_RETRY_DELAY : SECOND_RETRY_DELAY;
			Instant nextRun = now.plus(retryDelay);
			AnalysisAttempt retry = target.createRetryAttempt(nextNumber, now, nextRun);
			analysisAttemptRepository.save(retry);
			target.requeue(now);
		} else {
			target.markFailed(failure, now);
		}
	}

	private TargetHandle lockTarget(TargetKind targetKind, Long targetId) {
		if (targetKind == TargetKind.INITIAL_CHECKLIST) {
			Checklist checklist = checklistRepository.findByIdForUpdate(targetId).orElse(null);
			return checklist == null ? null : new ChecklistTarget(checklist);
		}
		if (targetKind == TargetKind.REVISION) {
			NoticeChange change = noticeChangeRepository.findByIdForUpdate(targetId).orElse(null);
			if (change == null) {
				return null;
			}
			Checklist targetChecklist = checklistRepository
					.findByNoticeVersion_IdForUpdate(change.getToVersion().getId())
					.orElse(null);
			if (targetChecklist == null) {
				return null;
			}
			return new RevisionTarget(change, targetChecklist);
		}
		Review review = reviewRepository.findByIdForUpdate(targetId).orElse(null);
		return review == null ? null : new ReviewTarget(review);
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

	private enum TargetKind {
		INITIAL_CHECKLIST, REVISION, DOCUMENT_REVIEW
	}

	private interface TargetHandle {
		boolean isReady();
		Long submitPrimaryId();
		default Long submitSecondaryId() {
			return null;
		}
		default boolean shouldDeferSubmission() {
			return false;
		}
		String expectedResultType();
		void markRunning(Instant now);
		void requeue(Instant now);
		void markFailed(FailureDetails failure, Instant now);
		Optional<AnalysisAttempt> findLatestAttempt();
		AnalysisAttempt createRetryAttempt(int nextNumber, Instant now, Instant nextRun);
		void applyResult(JsonNode resultNode, Instant now);
		default RevisionCompletedEvent revisionCompletedEvent(Instant now) {
			return null;
		}
	}

	private final class ChecklistTarget implements TargetHandle {
		private final Checklist checklist;

		private ChecklistTarget(Checklist checklist) {
			this.checklist = checklist;
		}

		@Override
		public boolean isReady() {
			return checklist.getStatus() == Checklist.Status.READY;
		}

		@Override
		public Long submitPrimaryId() {
			return checklist.getNoticeVersion().getId();
		}

		@Override
		public String expectedResultType() {
			return "INITIAL_CHECKLIST";
		}

		@Override
		public void markRunning(Instant now) {
			checklist.markRunning(now);
		}

		@Override
		public void requeue(Instant now) {
			checklist.requeue(now);
		}

		@Override
		public void markFailed(FailureDetails failure, Instant now) {
			checklist.markFailed(failure, now);
		}

		@Override
		public Optional<AnalysisAttempt> findLatestAttempt() {
			return analysisAttemptRepository.findFirstByChecklistIdOrderByAttemptNumberDesc(checklist.getId());
		}

		@Override
		public AnalysisAttempt createRetryAttempt(int nextNumber, Instant now, Instant nextRun) {
			return AnalysisAttempt.queuedForChecklist(
					checklist.getId(),
					checklist.getNoticeVersion().getId(),
					nextNumber,
					now,
					nextRun,
					nextRun.plus(ChecklistAnalysisService.ATTEMPT_TIMEOUT)
			);
		}

		@Override
		public void applyResult(JsonNode resultNode, Instant now) {
			InitialChecklistAnalysisResult parsed = fastApiAnalysisClient.parseInitialChecklistResult(resultNode);
			checklistAnalysisService.applyInitialChecklistResult(checklist, parsed, now);
		}
	}

	private final class RevisionTarget implements TargetHandle {
		private final NoticeChange noticeChange;
		private final Checklist targetChecklist;

		private RevisionTarget(NoticeChange noticeChange, Checklist targetChecklist) {
			this.noticeChange = noticeChange;
			this.targetChecklist = targetChecklist;
		}

		@Override
		public boolean isReady() {
			return noticeChange.getComparisonStatus() == NoticeChange.ComparisonStatus.READY
					&& targetChecklist.getStatus() == Checklist.Status.READY;
		}

		@Override
		public Long submitPrimaryId() {
			return noticeChange.getFromVersion().getId();
		}

		@Override
		public Long submitSecondaryId() {
			return noticeChange.getToVersion().getId();
		}

		@Override
		public boolean shouldDeferSubmission() {
			Optional<Checklist> previous = checklistRepository
					.findByNoticeVersion_Id(noticeChange.getFromVersion().getId());
			return previous.isPresent()
					&& (previous.get().getStatus() == Checklist.Status.QUEUED
							|| previous.get().getStatus() == Checklist.Status.RUNNING);
		}

		@Override
		public String expectedResultType() {
			return "REVISION";
		}

		@Override
		public void markRunning(Instant now) {
			noticeChange.markRunning();
			targetChecklist.markRunning(now);
		}

		@Override
		public void requeue(Instant now) {
			noticeChange.requeue();
			targetChecklist.requeue(now);
		}

		@Override
		public void markFailed(FailureDetails failure, Instant now) {
			noticeChange.markFailed(failure);
			targetChecklist.markFailed(failure, now);
		}

		@Override
		public Optional<AnalysisAttempt> findLatestAttempt() {
			return analysisAttemptRepository.findFirstByNoticeChangeIdOrderByAttemptNumberDesc(noticeChange.getId());
		}

		@Override
		public AnalysisAttempt createRetryAttempt(int nextNumber, Instant now, Instant nextRun) {
			return AnalysisAttempt.queuedForRevision(
					noticeChange.getId(),
					noticeChange.getToVersion().getId(),
					nextNumber,
					now,
					nextRun,
					nextRun.plus(RevisionAnalysisService.ATTEMPT_TIMEOUT)
			);
		}

		@Override
		public void applyResult(JsonNode resultNode, Instant now) {
			RevisionAnalysisResult parsed = fastApiAnalysisClient.parseRevisionResult(resultNode);
			revisionAnalysisService.applyRevisionResult(noticeChange, targetChecklist, parsed, now);
		}

		@Override
		public RevisionCompletedEvent revisionCompletedEvent(Instant now) {
			return new RevisionCompletedEvent(
					noticeChange.getToVersion().getNotice().getId(),
					targetChecklist.getId(),
					now
			);
		}
	}

	private final class ReviewTarget implements TargetHandle {
		private final Review review;

		private ReviewTarget(Review review) {
			this.review = review;
		}

		@Override
		public boolean isReady() {
			return review.getStatus() == Review.Status.READY;
		}

		@Override
		public Long submitPrimaryId() {
			return review.getId();
		}

		@Override
		public String expectedResultType() {
			return "DOCUMENT_REVIEW";
		}

		@Override
		public void markRunning(Instant now) {
			review.markRunning(now);
		}

		@Override
		public void requeue(Instant now) {
			review.requeue(now);
		}

		@Override
		public void markFailed(FailureDetails failure, Instant now) {
			review.markFailed(failure, now);
		}

		@Override
		public Optional<AnalysisAttempt> findLatestAttempt() {
			return analysisAttemptRepository.findFirstByReviewIdOrderByAttemptNumberDesc(review.getId());
		}

		@Override
		public AnalysisAttempt createRetryAttempt(int nextNumber, Instant now, Instant nextRun) {
			return AnalysisAttempt.queuedForReview(
					review.getId(),
					nextNumber,
					now,
					nextRun,
					nextRun.plus(ReviewAnalysisService.ATTEMPT_TIMEOUT)
			);
		}

		@Override
		public void applyResult(JsonNode resultNode, Instant now) {
			DocumentReviewAnalysisResult parsed = fastApiAnalysisClient.parseDocumentReviewResult(resultNode);
			reviewAnalysisService.applyDocumentReviewResult(review, parsed, now);
		}
	}

	private record ClaimedAttempt(
			Long attemptId,
			TargetKind targetKind,
			Long targetId,
			Long submitPrimaryId,
			Long submitSecondaryId,
			int attemptNumber,
			String idempotencyKey,
			String analysisId,
			Action action
	) {
	}

	private record RevisionCompletedEvent(Long noticeId, Long checklistId, Instant completedAt) {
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
