package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.exception.G2bLookupException;
import com.bidpatch.server.notice.exception.NoticeCollectionException;
import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem.Outcome;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.tracking.imports.service.NoticeImportCollectionService.CollectionResult;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class NoticeImportWorker {

	private static final Duration LEASE_TIMEOUT = Duration.ofMinutes(5);
	private static final FailureDetails SAVE_FAILED = new FailureDetails(
			"NOTICE_IMPORT_SAVE_FAILED", "추적 공고 또는 원문 버전을 저장하지 못했습니다.", true);
	private final NoticeImportRepository noticeImportRepository;
	private final NoticeImportItemRepository noticeImportItemRepository;
	private final NoticeImportTrackingService noticeImportTrackingService;
	private final NoticeImportCollectionService noticeImportCollectionService;
	private final G2bNoticeClient g2bNoticeClient;
	private final NoticeOriginalCollector noticeOriginalCollector;
	private final NotificationDispatchService notificationDispatchService;
	private final TransactionTemplate transactionTemplate;

	NoticeImportWorker(
			NoticeImportRepository noticeImportRepository,
			NoticeImportItemRepository noticeImportItemRepository,
			NoticeImportTrackingService noticeImportTrackingService,
			NoticeImportCollectionService noticeImportCollectionService,
			G2bNoticeClient g2bNoticeClient,
			NoticeOriginalCollector noticeOriginalCollector,
			NotificationDispatchService notificationDispatchService,
			PlatformTransactionManager transactionManager
	) {
		this.noticeImportRepository = noticeImportRepository;
		this.noticeImportItemRepository = noticeImportItemRepository;
		this.noticeImportTrackingService = noticeImportTrackingService;
		this.noticeImportCollectionService = noticeImportCollectionService;
		this.g2bNoticeClient = g2bNoticeClient;
		this.noticeOriginalCollector = noticeOriginalCollector;
		this.notificationDispatchService = notificationDispatchService;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	@Scheduled(fixedDelayString = "${bidpatch.import.poll-delay-ms:2000}",
			initialDelayString = "${bidpatch.import.poll-delay-ms:2000}")
	public void processNext() {
		if (!g2bNoticeClient.isConfigured()) {
			return;
		}
		Claim claim = transactionTemplate.execute(status -> claimNext());
		if (claim == null) {
			return;
		}
		for (Candidate candidate : claim.candidates()) {
			if (!Boolean.TRUE.equals(transactionTemplate.execute(status -> renew(claim)))) {
				return;
			}
			if (!process(claim, candidate)) {
				return;
			}
		}
		transactionTemplate.executeWithoutResult(status -> finish(claim));
	}

	private boolean process(Claim claim, Candidate candidate) {
		Resolution resolution = resolve(candidate);
		if (resolution.snapshot() == null) {
			StepOutcome outcome = transactionTemplate.execute(status -> recordUncollected(claim, candidate, resolution));
			dispatchFailureIfPresent(outcome);
			return outcome != null && outcome.continued();
		}

		G2bNoticeSnapshot snapshot = resolution.snapshot();
		StartCollection stage = prepareWithRetry(claim, candidate, snapshot);
		if (stage != StartCollection.DOWNLOAD) {
			return stage == StartCollection.FINISHED;
		}

		// The tracking row is visible while external files are collected, without holding a DB lock.
		CollectionResult result;
		try {
			result = new CollectionResult(noticeOriginalCollector.collect(snapshot), null);
		} catch (NoticeCollectionException ex) {
			result = new CollectionResult(null, new FailureDetails(ex.code(), ex.getMessage(), ex.retryable()));
		}
		return completeWithRetry(claim, candidate, snapshot, result);
	}

	private Claim claimNext() {
		Instant now = Instant.now();
		Instant staleBefore = now.minus(LEASE_TIMEOUT);
		List<Long> ids = noticeImportRepository.findClaimableIds(NoticeImport.Status.QUEUED, NoticeImport.Status.RUNNING,
				staleBefore, PageRequest.of(0, 1));
		if (ids.isEmpty()) {
			return null;
		}
		NoticeImport job = noticeImportRepository.findByIdForUpdate(ids.getFirst()).orElse(null);
		if (job == null || !job.canBeClaimed(staleBefore)) {
			return null;
		}
		String token = UUID.randomUUID().toString();
		job.claim(token, now);
		List<Candidate> candidates = noticeImportItemRepository.findByNoticeImport_IdOrderByPositionAsc(job.getId()).stream()
				.filter(item -> item.getOutcome() == null)
				.map(item -> new Candidate(item.getId(), item.getNoticeNumber(), item.getObservedRevision()))
				.toList();
		return new Claim(job.getId(), token, candidates);
	}

	private NoticeImport ownedJob(Claim claim) {
		return noticeImportRepository.findByIdForUpdate(claim.importId())
				.filter(job -> job.isClaimedBy(claim.token())).orElse(null);
	}

	private boolean renew(Claim claim) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return false;
		}
		job.recordProgress(Instant.now(), null);
		return true;
	}

	private Resolution resolve(Candidate candidate) {
		G2bNoticeSnapshot snapshot;
		try {
			snapshot = g2bNoticeClient.lookupLatest(candidate.number(), candidate.observedRevision()).orElse(null);
		} catch (G2bLookupException ex) {
			return Resolution.failed(ex.code(), ex.getMessage(), ex.retryable());
		}
		if (snapshot == null) {
			return Resolution.skipped(Outcome.UNVERIFIED, "NOTICE_NOT_FOUND");
		}
		if (snapshot.status() == Notice.Status.ENDED) {
			return Resolution.skipped(Outcome.SKIPPED_ENDED, "BID_ENDED");
		}
		if (snapshot.status() != Notice.Status.ACTIVE) {
			return Resolution.skipped(Outcome.UNVERIFIED, "STATUS_UNVERIFIED");
		}
		return new Resolution(snapshot, null, null, null);
	}

	private StartCollection prepareWithRetry(Claim claim, Candidate candidate, G2bNoticeSnapshot snapshot) {
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				return transactionTemplate.execute(status -> prepare(claim, candidate, snapshot));
			} catch (DataIntegrityViolationException | PessimisticLockingFailureException ex) {
				// A concurrent import may have created the notice between lookup and insertion.
			}
		}
		Resolution failure = Resolution.failed(SAVE_FAILED.code(), SAVE_FAILED.detail(), SAVE_FAILED.retryable());
		StepOutcome outcome = transactionTemplate.execute(status -> recordUncollected(claim, candidate, failure));
		dispatchFailureIfPresent(outcome);
		return outcome != null && outcome.continued() ? StartCollection.FINISHED : StartCollection.LEASE_LOST;
	}

	private StepOutcome recordUncollected(Claim claim, Candidate candidate, Resolution resolution) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return StepOutcome.leaseLost();
		}
		NoticeImportItem item = noticeImportItemRepository.findById(candidate.id()).orElseThrow();
		CollectionFailureNotification failureNotification = null;
		if (item.getTrackedNoticeId() != null) {
			FailureDetails failure = resolution.failure() != null ? resolution.failure()
					: new FailureDetails(resolution.reasonCode(), "수집할 원문을 찾지 못했습니다.", false);
			Long failedNoticeId = noticeImportCollectionService.failPendingCollection(job, item, failure);
			if (failedNoticeId != null) {
				failureNotification = new CollectionFailureNotification(
						failedNoticeId, item.getNoticeNumber(), "import-" + job.getId(), failure.detail(), Instant.now());
			}
		}
		item.finish(resolution.outcome(), item.getTrackedNoticeId(), resolution.reasonCode(),
				item.getConfirmedRevision(), null);
		job.recordProgress(Instant.now(), resolution.failure());
		return StepOutcome.ok(failureNotification);
	}

	private StartCollection prepare(Claim claim, Candidate candidate, G2bNoticeSnapshot snapshot) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return StartCollection.LEASE_LOST;
		}
		NoticeImportItem item = noticeImportItemRepository.findById(candidate.id()).orElseThrow();
		Instant now = Instant.now();
		Notice notice = noticeImportTrackingService.trackNotice(job.getUserId(), item, snapshot, now);
		return noticeImportCollectionService.startCollection(job, item, notice, snapshot, now)
				? StartCollection.DOWNLOAD : StartCollection.FINISHED;
	}

	private boolean completeWithRetry(Claim claim, Candidate candidate, G2bNoticeSnapshot snapshot,
			CollectionResult result) {
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				StepOutcome outcome = transactionTemplate.execute(
						status -> completeCollection(claim, candidate, snapshot, result));
				dispatchFailureIfPresent(outcome);
				return outcome != null && outcome.continued();
			} catch (DataIntegrityViolationException | PessimisticLockingFailureException ex) {
				// Any partial version write was rolled back with its attachments.
			}
		}
		CollectionResult failed = new CollectionResult(null, SAVE_FAILED);
		StepOutcome outcome = transactionTemplate.execute(
				status -> completeCollection(claim, candidate, snapshot, failed));
		dispatchFailureIfPresent(outcome);
		return outcome != null && outcome.continued();
	}

	private StepOutcome completeCollection(Claim claim, Candidate candidate, G2bNoticeSnapshot snapshot,
			CollectionResult result) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return StepOutcome.leaseLost();
		}
		NoticeImportItem item = noticeImportItemRepository.findById(candidate.id()).orElseThrow();
		Long failedNoticeId = noticeImportCollectionService.completeCollection(job, item, snapshot, result);
		CollectionFailureNotification failureNotification = null;
		if (failedNoticeId != null && result.failure() != null) {
			String label = snapshot.title() != null && !snapshot.title().isBlank()
					? snapshot.title() : snapshot.noticeNumber();
			failureNotification = new CollectionFailureNotification(
					failedNoticeId, label, "import-" + job.getId(), result.failure().detail(), Instant.now());
		}
		return StepOutcome.ok(failureNotification);
	}

	private void dispatchFailureIfPresent(StepOutcome outcome) {
		if (outcome == null || outcome.failureNotification() == null) {
			return;
		}
		CollectionFailureNotification failure = outcome.failureNotification();
		notificationDispatchService.notifyCollectionFailed(
				failure.noticeId(), failure.noticeLabel(), failure.sourceKey(),
				failure.failureDetail(), failure.occurredAt());
	}

	private void finish(Claim claim) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return;
		}
		List<NoticeImportItem> results = noticeImportItemRepository.findByNoticeImport_IdOrderByPositionAsc(job.getId());
		long failed = results.stream().filter(item -> item.getOutcome() == Outcome.FAILED).count();
		NoticeImport.Status status = failed == 0 ? NoticeImport.Status.COMPLETED
				: failed == results.size() ? NoticeImport.Status.FAILED : NoticeImport.Status.PARTIAL_FAILED;
		job.finish(status, Instant.now());
	}

	private record Candidate(Long id, String number, String observedRevision) { }
	private record Claim(Long importId, String token, List<Candidate> candidates) { }
	private enum StartCollection { DOWNLOAD, FINISHED, LEASE_LOST }
	private record CollectionFailureNotification(
			Long noticeId, String noticeLabel, String sourceKey, String failureDetail, Instant occurredAt) { }
	private record StepOutcome(boolean continued, CollectionFailureNotification failureNotification) {
		static StepOutcome ok(CollectionFailureNotification failureNotification) {
			return new StepOutcome(true, failureNotification);
		}
		static StepOutcome leaseLost() {
			return new StepOutcome(false, null);
		}
	}

	private record Resolution(G2bNoticeSnapshot snapshot, Outcome outcome, String reasonCode, FailureDetails failure) {
		static Resolution skipped(Outcome outcome, String reason) {
			return new Resolution(null, outcome, reason, null);
		}

		static Resolution failed(String code, String detail, boolean retryable) {
			return new Resolution(null, Outcome.FAILED, code, new FailureDetails(code, detail, retryable));
		}
	}
}
