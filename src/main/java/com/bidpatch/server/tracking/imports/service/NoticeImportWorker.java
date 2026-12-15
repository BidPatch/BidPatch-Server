package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.g2b.G2bLookupException;
import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.g2b.NoticeCollectionException;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.CollectedOriginals;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem.Outcome;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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
	private static final FailureDetails SUPERSEDED = new FailureDetails(
			"COLLECTION_SUPERSEDED", "다른 작업이 공고 원문 수집을 진행하고 있습니다.", true);
	private static final FailureDetails SAVE_FAILED = new FailureDetails(
			"NOTICE_IMPORT_SAVE_FAILED", "추적 공고 또는 원문 버전을 저장하지 못했습니다.", true);
	private final NoticeImportRepository noticeImportRepository;
	private final NoticeImportItemRepository noticeImportItemRepository;
	private final NoticeRepository noticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final NoticeAttachmentRepository noticeAttachmentRepository;
	private final TrackedNoticeRepository trackedNoticeRepository;
	private final G2bNoticeClient g2bNoticeClient;
	private final NoticeOriginalCollector noticeOriginalCollector;
	private final TransactionTemplate transactionTemplate;

	NoticeImportWorker(
			NoticeImportRepository noticeImportRepository,
			NoticeImportItemRepository noticeImportItemRepository,
			NoticeRepository noticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			NoticeAttachmentRepository noticeAttachmentRepository,
			TrackedNoticeRepository trackedNoticeRepository,
			G2bNoticeClient g2bNoticeClient,
			NoticeOriginalCollector noticeOriginalCollector,
			PlatformTransactionManager transactionManager
	) {
		this.noticeImportRepository = noticeImportRepository;
		this.noticeImportItemRepository = noticeImportItemRepository;
		this.noticeRepository = noticeRepository;
		this.noticeVersionRepository = noticeVersionRepository;
		this.noticeAttachmentRepository = noticeAttachmentRepository;
		this.trackedNoticeRepository = trackedNoticeRepository;
		this.g2bNoticeClient = g2bNoticeClient;
		this.noticeOriginalCollector = noticeOriginalCollector;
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
			return Boolean.TRUE.equals(transactionTemplate.execute(status -> recordUncollected(claim, candidate, resolution)));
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
		return Boolean.TRUE.equals(transactionTemplate.execute(status -> recordUncollected(claim, candidate, failure)))
				? StartCollection.FINISHED : StartCollection.LEASE_LOST;
	}

	private boolean recordUncollected(Claim claim, Candidate candidate, Resolution resolution) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return false;
		}
		NoticeImportItem item = noticeImportItemRepository.findById(candidate.id()).orElseThrow();
		if (item.getTrackedNoticeId() != null) {
			// A resumed lease can fail to reload an original after tracking has already been recorded.
			noticeRepository.findByNumberForUpdate(candidate.number()).filter(notice -> notice.isCollectingFor(job.getId()))
					.ifPresent(notice -> notice.failCollection(resolution.failure() != null ? resolution.failure()
							: new FailureDetails(resolution.reasonCode(), "수집할 원문을 찾지 못했습니다.", false)));
		}
		item.finish(resolution.outcome(), item.getTrackedNoticeId(), resolution.reasonCode(),
				item.getConfirmedRevision(), null);
		job.recordProgress(Instant.now(), resolution.failure());
		return true;
	}

	private StartCollection prepare(Claim claim, Candidate candidate, G2bNoticeSnapshot snapshot) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return StartCollection.LEASE_LOST;
		}
		NoticeImportItem item = noticeImportItemRepository.findById(candidate.id()).orElseThrow();
		Instant now = Instant.now();
		Notice notice = noticeRepository.findByNumberForUpdate(snapshot.noticeNumber()).orElseGet(() -> noticeRepository.saveAndFlush(
				new Notice(snapshot.noticeNumber(), snapshot.route(), snapshot.status(), now,
						Notice.CollectionStatus.QUEUED, null, null)));
		track(job.getUserId(), item, notice, snapshot.officialRevision(), now);

		NoticeVersion current = latestVersion(notice);
		if (current != null && supersedes(current.getOfficialRevision(), snapshot.officialRevision())) {
			finishItem(job, item, current, null, now);
			return StartCollection.FINISHED;
		}
		if (supersedes(notice.getCollectionRevision(), snapshot.officialRevision())) {
			finishItem(job, item, null, SUPERSEDED, now);
			return StartCollection.FINISHED;
		}

		notice.updatePublicStatus(snapshot.route(), snapshot.status(), now);
		notice.startCollection(job.getId(), snapshot.officialRevision());
		job.recordProgress(now, null);
		return StartCollection.DOWNLOAD;
	}

	private void track(Long userId, NoticeImportItem item, Notice notice, String confirmedRevision, Instant now) {
		TrackedNotice track = trackedNoticeRepository.findByUserIdAndNoticeId(userId, notice.getId()).orElse(null);
		Outcome outcome = Outcome.TRACKED;
		if (track == null) {
			track = trackedNoticeRepository.save(new TrackedNotice(userId, notice.getId(), now, null));
		} else if (track.getUntrackedAt() != null) {
			track.resumeTracking(now);
		} else if (!track.getId().equals(item.getTrackedNoticeId()) || item.getTrackingOutcome() == null) {
			outcome = Outcome.ALREADY_TRACKED;
		} else {
			outcome = item.getTrackingOutcome();
		}
		item.startTracking(track.getId(), outcome, confirmedRevision);
	}

	private boolean completeWithRetry(Claim claim, Candidate candidate, G2bNoticeSnapshot snapshot,
			CollectionResult result) {
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				return Boolean.TRUE.equals(transactionTemplate.execute(
						status -> completeCollection(claim, candidate, snapshot, result)));
			} catch (DataIntegrityViolationException | PessimisticLockingFailureException ex) {
				// Any partial version write was rolled back with its attachments.
			}
		}
		CollectionResult failed = new CollectionResult(null, SAVE_FAILED);
		return Boolean.TRUE.equals(transactionTemplate.execute(
				status -> completeCollection(claim, candidate, snapshot, failed)));
	}

	private boolean completeCollection(Claim claim, Candidate candidate, G2bNoticeSnapshot snapshot,
			CollectionResult result) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return false;
		}
		NoticeImportItem item = noticeImportItemRepository.findById(candidate.id()).orElseThrow();
		Notice notice = noticeRepository.findByNumberForUpdate(snapshot.noticeNumber()).orElseThrow();
		NoticeVersion current = latestVersion(notice);
		Instant now = Instant.now();
		boolean reuse = current != null && (supersedes(current.getOfficialRevision(), snapshot.officialRevision())
				|| sameSnapshot(current, snapshot, result.originals()));

		if (!notice.isCollectingFor(job.getId())) {
			// Another import owns the notice's pending collection. Its status and version are fenced.
			FailureDetails failure = reuse ? null : result.failure() != null ? result.failure() : SUPERSEDED;
			finishItem(job, item, reuse ? current : null, failure, now);
		} else if (reuse) {
			notice.finishCollection(now);
			finishItem(job, item, current, null, now);
		} else if (result.failure() != null) {
			notice.failCollection(result.failure());
			finishItem(job, item, null, result.failure(), now);
		} else {
			NoticeVersion saved = saveVersion(notice, current, snapshot, result.originals(), now);
			notice.finishCollection(now);
			finishItem(job, item, saved, null, now);
		}
		return true;
	}

	private NoticeVersion latestVersion(Notice notice) {
		return noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId()).orElse(null);
	}

	private NoticeVersion saveVersion(Notice notice, NoticeVersion current, G2bNoticeSnapshot snapshot,
			CollectedOriginals originals, Instant now) {
		int number = current == null ? 1 : current.getVersionNumber() + 1;
		NoticeVersion version = noticeVersionRepository.save(new NoticeVersion(notice, number, snapshot.officialRevision(),
				snapshot.noticeKind(), snapshot.title(), snapshot.noticeAgency(), snapshot.demandAgency(),
				snapshot.publishedAt(), snapshot.bidDeadlineAt(), snapshot.sourceUrl(), originals.documentRef(),
				originals.sourceMetadataHash(), originals.snapshotHash(), now));
		noticeAttachmentRepository.saveAll(originals.attachments().stream()
				.map(file -> new NoticeAttachment(version, file.fileName(), file.sourceUrl(), file.storageKey(), file.contentSha256()))
				.toList());
		return version;
	}

	private static boolean sameSnapshot(NoticeVersion current, G2bNoticeSnapshot candidate, CollectedOriginals originals) {
		return originals != null && Objects.equals(current.getOfficialRevision(), candidate.officialRevision())
				&& current.getSnapshotHash().equals(originals.snapshotHash());
	}

	private static void finishItem(NoticeImport job, NoticeImportItem item, NoticeVersion version,
			FailureDetails failure, Instant now) {
		item.finish(failure == null ? item.getTrackingOutcome() : Outcome.FAILED, item.getTrackedNoticeId(),
				failure == null ? null : failure.code(), item.getConfirmedRevision(),
				version == null ? null : version.getOfficialRevision());
		job.recordProgress(now, failure);
	}

	private static boolean supersedes(String existing, String received) {
		return existing != null && existing.matches("[0-9]+")
				&& (received == null || new BigInteger(existing).compareTo(new BigInteger(received)) > 0);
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
	private record CollectionResult(CollectedOriginals originals, FailureDetails failure) { }
	private enum StartCollection { DOWNLOAD, FINISHED, LEASE_LOST }

	private record Resolution(G2bNoticeSnapshot snapshot, Outcome outcome, String reasonCode, FailureDetails failure) {
		static Resolution skipped(Outcome outcome, String reason) {
			return new Resolution(null, outcome, reason, null);
		}

		static Resolution failed(String code, String detail, boolean retryable) {
			return new Resolution(null, Outcome.FAILED, code, new FailureDetails(code, detail, retryable));
		}
	}
}
