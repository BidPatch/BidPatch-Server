package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.domain.NoticePublicMetadata;
import com.bidpatch.server.notice.g2b.G2bLookupException;
import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.repository.NoticePublicMetadataRepository;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem.Outcome;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.io.IOException;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
	private final NoticeImportRepository imports;
	private final NoticeImportItemRepository items;
	private final NoticeRepository notices;
	private final NoticePublicMetadataRepository metadata;
	private final TrackedNoticeRepository tracked;
	private final G2bNoticeClient client;
	private final NoticeMetadataReceipts receipts;
	private final TransactionTemplate transaction;

	NoticeImportWorker(NoticeImportRepository imports, NoticeImportItemRepository items, NoticeRepository notices,
			NoticePublicMetadataRepository metadata, TrackedNoticeRepository tracked, G2bNoticeClient client,
			NoticeMetadataReceipts receipts, PlatformTransactionManager transactionManager) {
		this.imports = imports;
		this.items = items;
		this.notices = notices;
		this.metadata = metadata;
		this.tracked = tracked;
		this.client = client;
		this.receipts = receipts;
		this.transaction = new TransactionTemplate(transactionManager);
	}

	@Scheduled(fixedDelayString = "${bidpatch.import.poll-delay-ms:2000}",
			initialDelayString = "${bidpatch.import.poll-delay-ms:2000}")
	public void processNext() {
		if (!client.isConfigured()) {
			return;
		}
		Claim claim = transaction.execute(status -> claimNext());
		if (claim == null) {
			return;
		}
		for (Candidate candidate : claim.candidates()) {
			if (!Boolean.TRUE.equals(transaction.execute(status -> renew(claim)))) {
				return;
			}
			Resolution resolution = resolve(candidate);
			if (!recordWithRetry(claim, candidate, resolution)) {
				return;
			}
		}
		transaction.executeWithoutResult(status -> finish(claim));
	}

	private Claim claimNext() {
		Instant now = Instant.now();
		Instant staleBefore = now.minus(LEASE_TIMEOUT);
		List<Long> ids = imports.findClaimableIds(NoticeImport.Status.QUEUED, NoticeImport.Status.RUNNING,
				staleBefore, PageRequest.of(0, 1));
		if (ids.isEmpty()) {
			return null;
		}
		NoticeImport job = imports.findByIdForUpdate(ids.getFirst()).orElse(null);
		if (job == null || !job.canBeClaimed(staleBefore)) {
			return null;
		}
		String token = UUID.randomUUID().toString();
		job.claim(token, now);
		List<Candidate> candidates = items.findByNoticeImport_IdOrderByPositionAsc(job.getId()).stream()
				.filter(item -> item.getOutcome() == null)
				.map(item -> new Candidate(item.getId(), item.getNoticeNumber(), item.getOfficialRevision()))
				.toList();
		return new Claim(job.getId(), token, candidates);
	}

	private NoticeImport ownedJob(Claim claim) {
		return imports.findByIdForUpdate(claim.importId())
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
			snapshot = client.lookupLatest(candidate.number(), candidate.observedRevision()).orElse(null);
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
		try {
			return new Resolution(snapshot, receipts.save(snapshot.sourceMetadataJson()), null, null, null);
		} catch (IOException ex) {
			return Resolution.failed("METADATA_STORAGE_FAILED", "공고 조회 결과를 저장하지 못했습니다.", true);
		}
	}

	private boolean recordWithRetry(Claim claim, Candidate candidate, Resolution resolution) {
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				return Boolean.TRUE.equals(transaction.execute(status -> record(claim, candidate, resolution)));
			} catch (DataIntegrityViolationException | PessimisticLockingFailureException ex) {
				// A concurrent import may have created the notice between lookup and insertion.
			}
		}
		Resolution failure = Resolution.failed("NOTICE_IMPORT_SAVE_FAILED", "추적 공고를 저장하지 못했습니다.", true);
		return Boolean.TRUE.equals(transaction.execute(status -> record(claim, candidate, failure)));
	}

	private boolean record(Claim claim, Candidate candidate, Resolution resolution) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return false;
		}
		NoticeImportItem item = items.findById(candidate.id()).orElseThrow();
		Instant now = Instant.now();
		if (resolution.snapshot() != null) {
			track(job.getUserId(), item, resolution.snapshot(), resolution.receipt(), now);
		} else {
			item.finish(resolution.outcome(), null, resolution.reasonCode());
		}
		job.recordProgress(now, resolution.failure());
		return true;
	}

	private void track(Long userId, NoticeImportItem item, G2bNoticeSnapshot snapshot,
			NoticeMetadataReceipts.Receipt receipt, Instant now) {
		Notice notice = notices.findByNumberForUpdate(snapshot.noticeNumber()).orElseGet(() -> notices.saveAndFlush(
				new Notice(snapshot.noticeNumber(), snapshot.route(), snapshot.status(), now,
						Notice.CollectionStatus.QUEUED, null, null)));
		Optional<NoticePublicMetadata> previous = metadata.findById(notice.getId());
		if (previous.isEmpty() || !supersedes(previous.get().getOfficialRevision(), snapshot.officialRevision())) {
			notice.updatePublicStatus(snapshot.route(), snapshot.status(), now);
			metadata.save(new NoticePublicMetadata(notice.getId(), snapshot.officialRevision(), snapshot.title(),
					snapshot.noticeKind(), snapshot.noticeAgency(), snapshot.demandAgency(), snapshot.publishedAt(),
					snapshot.bidDeadlineAt(), snapshot.sourceUrl(), receipt.ref(), receipt.sha256(), now));
		}
		Optional<TrackedNotice> existing = tracked.findByUserIdAndNoticeId(userId, notice.getId());
		if (existing.isPresent()) {
			TrackedNotice track = existing.get();
			if (track.getUntrackedAt() != null) {
				track.resumeTracking(now);
				item.finish(Outcome.TRACKED, track.getId(), null);
			} else {
				item.finish(Outcome.ALREADY_TRACKED, track.getId(), null);
			}
			return;
		}
		TrackedNotice track = tracked.save(new TrackedNotice(userId, notice.getId(), now, null));
		item.finish(Outcome.TRACKED, track.getId(), null);
	}

	private static boolean supersedes(String existing, String received) {
		return existing != null && (received == null || new BigInteger(existing).compareTo(new BigInteger(received)) > 0);
	}

	private void finish(Claim claim) {
		NoticeImport job = ownedJob(claim);
		if (job == null) {
			return;
		}
		List<NoticeImportItem> results = items.findByNoticeImport_IdOrderByPositionAsc(job.getId());
		long failed = results.stream().filter(item -> item.getOutcome() == Outcome.FAILED).count();
		NoticeImport.Status status = failed == 0 ? NoticeImport.Status.COMPLETED
				: failed == results.size() ? NoticeImport.Status.FAILED : NoticeImport.Status.PARTIAL_FAILED;
		job.finish(status, Instant.now());
	}

	private record Candidate(Long id, String number, String observedRevision) { }
	private record Claim(Long importId, String token, List<Candidate> candidates) { }
	private record Resolution(G2bNoticeSnapshot snapshot, NoticeMetadataReceipts.Receipt receipt,
			Outcome outcome, String reasonCode, FailureDetails failure) {
		static Resolution skipped(Outcome outcome, String reason) {
			return new Resolution(null, null, outcome, reason, null);
		}

		static Resolution failed(String code, String detail, boolean retryable) {
			return new Resolution(null, null, Outcome.FAILED, code, new FailureDetails(code, detail, retryable));
		}
	}
}
