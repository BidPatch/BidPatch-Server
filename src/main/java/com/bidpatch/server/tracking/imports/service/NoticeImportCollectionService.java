package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.change.service.RevisionAnalysisService;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.CollectedOriginals;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem.Outcome;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class NoticeImportCollectionService {

	private static final FailureDetails SUPERSEDED = new FailureDetails(
			"COLLECTION_SUPERSEDED", "다른 작업이 공고 원문 수집을 진행하고 있습니다.", true);
	private final NoticeRepository noticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final NoticeAttachmentRepository noticeAttachmentRepository;
	private final ChecklistAnalysisService checklistAnalysisService;
	private final RevisionAnalysisService revisionAnalysisService;

	Long failPendingCollection(NoticeImport job, NoticeImportItem item, FailureDetails failure) {
		// A reclaimed job may have started collection before the latest lookup failed.
		return noticeRepository.findByNumberForUpdate(item.getNoticeNumber())
				.filter(notice -> notice.isCollectingFor(job.getId()))
				.map(notice -> {
					notice.failCollection(failure);
					return notice.getId();
				})
				.orElse(null);
	}

	boolean startCollection(NoticeImport job, NoticeImportItem item, Notice notice,
			G2bNoticeSnapshot snapshot, Instant now) {
		NoticeVersion current = latestVersion(notice);
		if (current != null && supersedes(current.getOfficialRevision(), snapshot.officialRevision())) {
			finishItem(job, item, current, null, now);
			return false;
		}
		if (supersedes(notice.getCollectionRevision(), snapshot.officialRevision())) {
			finishItem(job, item, null, SUPERSEDED, now);
			return false;
		}

		notice.updatePublicStatus(snapshot.route(), snapshot.status(), now);
		notice.startCollection(job.getId(), snapshot.officialRevision());
		job.recordProgress(now, null);
		return true;
	}

	Long completeCollection(NoticeImport job, NoticeImportItem item, G2bNoticeSnapshot snapshot, CollectionResult result) {
		Notice notice = noticeRepository.findByNumberForUpdate(snapshot.noticeNumber()).orElseThrow();
		NoticeVersion current = latestVersion(notice);
		Instant now = Instant.now();
		boolean reuse = current != null && (supersedes(current.getOfficialRevision(), snapshot.officialRevision())
				|| sameSnapshot(current, snapshot, result.originals()));

		boolean ownsCollection = notice.isCollectingFor(job.getId());
		if (reuse) {
			if (!supersedes(current.getOfficialRevision(), snapshot.officialRevision())) {
				// Same files as the latest version: keep its fingerprint in step with the hourly comparison.
				current.refreshSourceMetadataHash(result.originals().sourceMetadataHash());
			}
			if (ownsCollection) {
				notice.finishCollection(now);
			}
			finishItem(job, item, current, null, now);
			return null;
		} else if (!ownsCollection) {
			// Another import owns the notice. Only this import's item may change.
			finishItem(job, item, null, Objects.requireNonNullElse(result.failure(), SUPERSEDED), now);
			return null;
		} else if (result.failure() != null) {
			notice.failCollection(result.failure());
			finishItem(job, item, null, result.failure(), now);
			return notice.getId();
		} else {
			NoticeVersion savedVersion = saveVersion(notice, current, snapshot, result.originals(), now);
			notice.finishCollection(now);
			finishItem(job, item, savedVersion, null, now);
			return null;
		}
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
				.map(file -> new NoticeAttachment(version, file.fileName(), file.sourceUrl(), file.storageKey(),
						file.contentSha256(), file.documentKind(), file.sourceSequence()))
				.toList());
		if (version.getVersionNumber() == 1) {
			checklistAnalysisService.enqueueInitialChecklist(version, now);
		} else if (current != null) {
			revisionAnalysisService.enqueueRevision(current, version, now);
		}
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

	record CollectionResult(CollectedOriginals originals, FailureDetails failure) { }
}
