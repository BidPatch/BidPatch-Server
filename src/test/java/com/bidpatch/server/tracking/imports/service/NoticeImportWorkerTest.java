package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.change.service.RevisionAnalysisService;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.exception.G2bLookupException;
import com.bidpatch.server.notice.exception.NoticeCollectionException;
import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.CollectedAttachment;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.CollectedOriginals;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NoticeImportWorkerTest {

	private static final String NUMBER = "R26BK01503660";
	private final NoticeImportRepository imports = mock(NoticeImportRepository.class);
	private final NoticeImportItemRepository items = mock(NoticeImportItemRepository.class);
	private final NoticeRepository notices = mock(NoticeRepository.class);
	private final NoticeVersionRepository versions = mock(NoticeVersionRepository.class);
	private final NoticeAttachmentRepository attachments = mock(NoticeAttachmentRepository.class);
	private final ChecklistAnalysisService checklistAnalysisService = mock(ChecklistAnalysisService.class);
	private final RevisionAnalysisService revisionAnalysisService = mock(RevisionAnalysisService.class);
	private final TrackedNoticeRepository tracked = mock(TrackedNoticeRepository.class);
	private final G2bNoticeClient client = mock(G2bNoticeClient.class);
	private final NoticeOriginalCollector collector = mock(NoticeOriginalCollector.class);
	private final NotificationDispatchService notificationDispatchService = mock(NotificationDispatchService.class);
	private final Map<String, Notice> savedNotices = new HashMap<>();
	private final Map<Long, NoticeVersion> latest = new HashMap<>();
	private final Map<Long, TrackedNotice> trackedNotices = new HashMap<>();

	@BeforeEach
	void captureWrites() {
		when(notices.findByNumberForUpdate(any())).thenAnswer(call -> Optional.ofNullable(savedNotices.get(call.getArgument(0))));
		doAnswer(call -> {
			Notice notice = call.getArgument(0);
			ReflectionTestUtils.setField(notice, "id", 55L + savedNotices.size());
			savedNotices.put(notice.getNoticeNumber(), notice);
			return notice;
		}).when(notices).saveAndFlush(any(Notice.class));
		when(versions.findFirstByNotice_IdOrderByVersionNumberDesc(any()))
				.thenAnswer(call -> Optional.ofNullable(latest.get(call.getArgument(0))));
		doAnswer(call -> {
			NoticeVersion version = call.getArgument(0);
			latest.put(version.getNotice().getId(), version);
			return version;
		}).when(versions).save(any(NoticeVersion.class));
		when(tracked.findByUserIdAndNoticeId(any(), any()))
				.thenAnswer(call -> Optional.ofNullable(trackedNotices.get(call.getArgument(1))));
		doAnswer(call -> {
			TrackedNotice track = call.getArgument(0);
			ReflectionTestUtils.setField(track, "id", 78L + trackedNotices.size());
			trackedNotices.put(track.getNoticeId(), track);
			return track;
		}).when(tracked).save(any(TrackedNotice.class));
	}

	@Test
	void tracksAnActiveNoticeBeforeSavingItsVersionAndAttachments() {
		NoticeImport job = createJob();
		NoticeImportItem item = item(job, 1L, NUMBER, "002");
		G2bNoticeSnapshot snapshot = snapshot("003", Notice.Status.ACTIVE);
		when(client.lookupLatest(NUMBER, "002")).thenReturn(Optional.of(snapshot));
		when(collector.collect(snapshot)).thenAnswer(call -> {
			Notice pending = savedNotices.get(NUMBER);
			assertThat(pending.getCollectionStatus()).isEqualTo(Notice.CollectionStatus.RUNNING);
			assertThat(item.getOutcome()).isNull();
			assertThat(item.getTrackedNoticeId()).isEqualTo(78L);
			assertThat(latest).isEmpty();
			return originals("snapshot-1");
		});
		worker(job, List.of(item)).processNext();

		assertThat(job.getStatus()).isEqualTo(NoticeImport.Status.COMPLETED);
		assertThat(item.getObservedRevision()).isEqualTo("002");
		assertThat(item.getConfirmedRevision()).isEqualTo("003");
		assertThat(item.getCollectedRevision()).isEqualTo("003");
		assertThat(item.getOutcome()).isEqualTo(NoticeImportItem.Outcome.TRACKED);
		assertThat(item.getTrackedNoticeId()).isEqualTo(78L);
		assertThat(savedNotices.get(NUMBER).getCollectionStatus()).isEqualTo(Notice.CollectionStatus.READY);
		assertThat(savedNotices.get(NUMBER).getLastContentVerifiedAt()).isNotNull();
		NoticeVersion version = latest.get(55L);
		assertThat(version.getVersionNumber()).isEqualTo(1);
		assertThat(version.getOfficialRevision()).isEqualTo(item.getCollectedRevision());
		assertThat(version.getTitle()).isEqualTo("Official title");
		assertThat(version.getDocumentRef()).isEqualTo("notices/body.pdf");
		verify(attachments).saveAll(argThat(files -> {
			Iterator<NoticeAttachment> iterator = files.iterator();
			if (!iterator.hasNext()) return false;
			NoticeAttachment file = iterator.next();
			return file.getNoticeVersion() == version && file.getStorageKey().equals("notices/spec.pdf")
					&& file.getContentSha256().equals("attachment-hash") && file.getDocumentKind().equals("과업지시서")
					&& file.getSourceSequence() == 2 && !iterator.hasNext();
		}));
	}

	@Test
	void failedTrackingLockIsRetriedBeforeRecordingARetryableFailure() {
		NoticeImport job = createJob();
		NoticeImportItem item = item(job, 1L, NUMBER, "001");
		when(client.lookupLatest(NUMBER, "001")).thenReturn(Optional.of(snapshot("003", Notice.Status.ACTIVE)));
		when(notices.findByNumberForUpdate(NUMBER)).thenThrow(new PessimisticLockingFailureException("busy"));

		worker(job, List.of(item)).processNext();

		verify(notices, times(2)).findByNumberForUpdate(NUMBER);
		verifyNoInteractions(collector, versions, attachments, tracked);
		assertThat(job.getStatus()).isEqualTo(NoticeImport.Status.FAILED);
		assertThat(job.getFailure().retryable()).isTrue();
		assertThat(item.getReasonCode()).isEqualTo("NOTICE_IMPORT_SAVE_FAILED");
		assertThat(item.getTrackedNoticeId()).isNull();
	}

	@Test
	void retriesSavingWithoutRepeatingTheDownloadOrTracking() {
		NoticeImport job = createJob();
		NoticeImportItem item = item(job, 1L, NUMBER, "001");
		G2bNoticeSnapshot snapshot = snapshot("003", Notice.Status.ACTIVE);
		when(client.lookupLatest(NUMBER, "001")).thenReturn(Optional.of(snapshot));
		when(collector.collect(snapshot)).thenAnswer(call -> {
			when(notices.findByNumberForUpdate(NUMBER))
					.thenThrow(new PessimisticLockingFailureException("busy"))
					.thenReturn(Optional.of(savedNotices.get(NUMBER)));
			return originals("downloaded-once");
		});

		worker(job, List.of(item)).processNext();

		verify(collector).collect(snapshot);
		verify(tracked).save(any(TrackedNotice.class));
		verify(versions).save(any(NoticeVersion.class));
		verify(attachments).saveAll(any());
		assertThat(item.getCollectedRevision()).isEqualTo("003");
		assertThat(job.getStatus()).isEqualTo(NoticeImport.Status.COMPLETED);
	}

	@Test
	void reusesAnAlreadyCollectedNewerVersionWithoutOverwritingIt() {
		register(1L, "001", snapshot("004", Notice.Status.ACTIVE), originals("new"));
		G2bNoticeSnapshot older = snapshot("003", Notice.Status.ACTIVE);
		when(client.lookupLatest(NUMBER, null)).thenReturn(Optional.of(older));
		NoticeImport job = createJob(402L);
		NoticeImportItem item = item(job, 2L, NUMBER, null);
		worker(job, List.of(item)).processNext();

		assertThat(item.getOutcome()).isEqualTo(NoticeImportItem.Outcome.ALREADY_TRACKED);
		assertThat(item.getTrackedNoticeId()).isEqualTo(78L);
		assertThat(item.getObservedRevision()).isNull();
		assertThat(item.getConfirmedRevision()).isEqualTo("003");
		assertThat(item.getCollectedRevision()).isEqualTo("004");
		assertThat(latest.get(55L).getOfficialRevision()).isEqualTo("004");
		verify(collector, never()).collect(older);
		verify(versions, times(1)).save(any(NoticeVersion.class));
	}

	@Test
	void storesAnotherVersionOnlyWhenTheOriginalsOrOfficialRevisionChange() {
		G2bNoticeSnapshot revision3 = snapshot("003", Notice.Status.ACTIVE);
		register(1L, null, revision3, originals("original"));
		register(2L, null, revision3, originals("original", "changed-metadata-hash"));
		assertThat(latest.get(55L).getVersionNumber()).isEqualTo(1);
		// Same files: the version keeps its originals but follows the latest lookup fingerprint.
		assertThat(latest.get(55L).getSourceMetadataHash()).isEqualTo("changed-metadata-hash");
		assertThat(latest.get(55L).getSnapshotHash()).isEqualTo("original");

		register(3L, null, revision3, originals("new-attachment"));
		assertThat(latest.get(55L).getVersionNumber()).isEqualTo(2);

		register(4L, null, snapshot("004", Notice.Status.ACTIVE), originals("new-attachment"));
		assertThat(latest.get(55L).getVersionNumber()).isEqualTo(3);
		verify(attachments, times(3)).saveAll(any());
	}

	@Test
	void failedCollectionKeepsTheLastCompleteVersionAndCanBeRetried() {
		register(1L, null, snapshot("002", Notice.Status.ACTIVE), originals("old"));
		NoticeVersion previous = latest.get(55L);
		G2bNoticeSnapshot revision3 = snapshot("003", Notice.Status.ACTIVE);
		NoticeImport job = createJob(402L);
		NoticeImportItem item = item(job, 2L, NUMBER, null);
		when(client.lookupLatest(NUMBER, null)).thenReturn(Optional.of(revision3));
		when(collector.collect(revision3)).thenThrow(new NoticeCollectionException(
				"ORIGINAL_DOWNLOAD_TIMEOUT", "원문 조회에 실패했습니다.", true));

		worker(job, List.of(item)).processNext();

		assertThat(job.getStatus()).isEqualTo(NoticeImport.Status.FAILED);
		assertThat(job.getFailure().retryable()).isTrue();
		assertThat(item.getOutcome()).isEqualTo(NoticeImportItem.Outcome.FAILED);
		assertThat(item.getTrackedNoticeId()).isEqualTo(78L);
		assertThat(item.getConfirmedRevision()).isEqualTo("003");
		assertThat(item.getCollectedRevision()).isNull();
		assertThat(savedNotices.get(NUMBER).getCollectionStatus()).isEqualTo(Notice.CollectionStatus.FAILED);
		assertThat(latest.get(55L)).isSameAs(previous);

		register(3L, null, revision3, originals("retry"));
		assertThat(savedNotices.get(NUMBER).getCollectionStatus()).isEqualTo(Notice.CollectionStatus.READY);
		assertThat(savedNotices.get(NUMBER).getCollectionFailure()).isNull();
		assertThat(latest.get(55L).getVersionNumber()).isEqualTo(2);
		assertThat(latest.get(55L).getOfficialRevision()).isEqualTo("003");
	}

	@Test
	void staleLeaseCannotPublishAndReclaimedImportRetainsTheTrackingOutcome() {
		NoticeImport job = createJob();
		NoticeImportItem item = item(job, 1L, NUMBER, null);
		G2bNoticeSnapshot snapshot = snapshot("003", Notice.Status.ACTIVE);
		when(client.lookupLatest(NUMBER, null)).thenReturn(Optional.of(snapshot));
		when(collector.collect(snapshot)).thenAnswer(call -> {
			job.claim("superseding-lease", Instant.EPOCH);
			return originals("stale-worker");
		}).thenReturn(originals("reclaimed-worker"));
		NoticeImportWorker worker = worker(job, List.of(item));

		worker.processNext();
		assertThat(item.getOutcome()).isNull();
		assertThat(item.getTrackingOutcome()).isEqualTo(NoticeImportItem.Outcome.TRACKED);
		assertThat(latest).isEmpty();

		worker.processNext();
		assertThat(item.getOutcome()).isEqualTo(NoticeImportItem.Outcome.TRACKED);
		assertThat(latest.get(55L).getSnapshotHash()).isEqualTo("reclaimed-worker");
		verify(tracked, times(1)).save(any(TrackedNotice.class));
	}

	@Test
	void olderFailedDownloadCannotReplaceANewerReadyVersionFromAnotherImport() {
		NoticeImport olderJob = createJob();
		NoticeImportItem olderItem = item(olderJob, 1L, NUMBER, null);
		G2bNoticeSnapshot older = snapshot("003", Notice.Status.ACTIVE);
		when(client.lookupLatest(NUMBER, null)).thenReturn(Optional.of(older));
		when(collector.collect(older)).thenAnswer(call -> {
			register(2L, "003", snapshot("004", Notice.Status.ACTIVE), originals("newer"));
			throw new NoticeCollectionException("ORIGINAL_DOWNLOAD_TIMEOUT", "원문 조회에 실패했습니다.", true);
		});

		worker(olderJob, List.of(olderItem)).processNext();

		assertThat(savedNotices.get(NUMBER).getCollectionStatus()).isEqualTo(Notice.CollectionStatus.READY);
		assertThat(savedNotices.get(NUMBER).getCollectionFailure()).isNull();
		assertThat(latest.get(55L).getOfficialRevision()).isEqualTo("004");
		assertThat(olderItem.getConfirmedRevision()).isEqualTo("003");
		assertThat(olderItem.getCollectedRevision()).isEqualTo("004");
		verify(versions, times(1)).save(any(NoticeVersion.class));
	}

	@Test
	void distinguishesAnEmptyLookupFromAGatewayFailureWithoutTrackingEither() {
		NoticeImport job = createJob();
		NoticeImportItem missing = item(job, 1L, "R26BK01503660", null);
		NoticeImportItem failed = item(job, 2L, "R26BK01503661", "002");
		NoticeImportItem ended = item(job, 3L, "R26BK01503662", null);
		when(client.lookupLatest(missing.getNoticeNumber(), null)).thenReturn(Optional.empty());
		when(client.lookupLatest(failed.getNoticeNumber(), "002"))
				.thenThrow(new G2bLookupException(G2bLookupException.Reason.UPSTREAM_UNAVAILABLE));
		when(client.lookupLatest(ended.getNoticeNumber(), null)).thenReturn(Optional.of(new G2bNoticeSnapshot(
				ended.getNoticeNumber(), Notice.ProcurementRoute.SERVICE, "000", "Ended notice", null, null, null,
				null, Instant.EPOCH, null, "{}", Notice.Status.ENDED)));

		worker(job, List.of(missing, failed, ended)).processNext();

		assertThat(job.getStatus()).isEqualTo(NoticeImport.Status.PARTIAL_FAILED);
		assertThat(job.getFailure().retryable()).isTrue();
		assertThat(missing.getOutcome()).isEqualTo(NoticeImportItem.Outcome.UNVERIFIED);
		assertThat(failed.getOutcome()).isEqualTo(NoticeImportItem.Outcome.FAILED);
		assertThat(failed.getReasonCode()).isEqualTo("UPSTREAM_UNAVAILABLE");
		assertThat(ended.getOutcome()).isEqualTo(NoticeImportItem.Outcome.SKIPPED_ENDED);
		assertThat(failed.getObservedRevision()).isEqualTo("002");
		assertThat(failed.getConfirmedRevision()).isNull();
		assertThat(ended.getConfirmedRevision()).isNull();
		verifyNoInteractions(notices, versions, tracked, collector, attachments);
	}

	@Test
	void resumesUntrackedActiveNoticeButDoesNotReactivateUntrackedEndedNotice() {
		register(1L, null, snapshot("003", Notice.Status.ACTIVE), originals("v1"));
		TrackedNotice existingTracking = trackedNotices.get(55L);
		Instant untrackedAt = Instant.parse("2026-12-15T05:00:00Z");
		existingTracking.untrack(untrackedAt);

		NoticeImport endedJob = createJob(410L);
		NoticeImportItem endedItem = item(endedJob, 10L, NUMBER, null);
		when(client.lookupLatest(NUMBER, null)).thenReturn(Optional.of(snapshot("003", Notice.Status.ENDED)));
		worker(endedJob, List.of(endedItem)).processNext();

		assertThat(endedItem.getOutcome()).isEqualTo(NoticeImportItem.Outcome.SKIPPED_ENDED);
		assertThat(existingTracking.getUntrackedAt()).isEqualTo(untrackedAt);

		NoticeImport activeJob = createJob(411L);
		NoticeImportItem activeItem = item(activeJob, 11L, NUMBER, null);
		G2bNoticeSnapshot activeSnapshot = snapshot("003", Notice.Status.ACTIVE);
		when(client.lookupLatest(NUMBER, null)).thenReturn(Optional.of(activeSnapshot));
		when(collector.collect(activeSnapshot)).thenReturn(originals("v1"));
		worker(activeJob, List.of(activeItem)).processNext();

		assertThat(activeItem.getOutcome()).isEqualTo(NoticeImportItem.Outcome.TRACKED);
		assertThat(activeItem.getTrackedNoticeId()).isEqualTo(existingTracking.getId());
		assertThat(existingTracking.getUntrackedAt()).isNull();
	}

	private NoticeImportWorker worker(NoticeImport job, List<NoticeImportItem> candidates) {
		when(client.isConfigured()).thenReturn(true);
		when(imports.findClaimableIds(any(), any(), any(), any())).thenReturn(List.of(job.getId()));
		when(imports.findByIdForUpdate(job.getId())).thenReturn(Optional.of(job));
		when(items.findByNoticeImport_IdOrderByPositionAsc(job.getId())).thenReturn(candidates);
		for (NoticeImportItem item : candidates) {
			when(items.findById(item.getId())).thenReturn(Optional.of(item));
		}
		PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
		when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
		NoticeImportTrackingService trackingService = new NoticeImportTrackingService(notices, tracked);
		NoticeImportCollectionService collectionService = new NoticeImportCollectionService(
				notices, versions, attachments, checklistAnalysisService, revisionAnalysisService);
		return new NoticeImportWorker(imports, items, trackingService, collectionService,
				client, collector, notificationDispatchService, manager);
	}

	private void register(long id, String observedRevision, G2bNoticeSnapshot snapshot, CollectedOriginals originals) {
		NoticeImport job = createJob(400L + id);
		NoticeImportItem item = item(job, id, NUMBER, observedRevision);
		when(client.lookupLatest(NUMBER, observedRevision)).thenReturn(Optional.of(snapshot));
		doAnswer(call -> originals).when(collector).collect(snapshot);
		worker(job, List.of(item)).processNext();
		assertThat(job.getStatus()).isEqualTo(NoticeImport.Status.COMPLETED);
	}

	private static CollectedOriginals originals(String hash) {
		return originals(hash, "metadata-hash");
	}

	private static CollectedOriginals originals(String hash, String metadataHash) {
		return new CollectedOriginals("notices/body.pdf", metadataHash, hash, List.of(new CollectedAttachment(
				"규격서.pdf", "https://www.g2b.go.kr/spec.pdf", "notices/spec.pdf", "attachment-hash", "과업지시서", 2)));
	}

	private static G2bNoticeSnapshot snapshot(String revision, Notice.Status status) {
		return new G2bNoticeSnapshot(NUMBER, Notice.ProcurementRoute.SERVICE, revision, "Official title", "정정공고",
				"Agency", "Demand agency", Instant.parse("2026-06-01T00:00:00Z"), Instant.parse("2026-07-01T00:00:00Z"),
				"https://www.g2b.go.kr/", "{}", status);
	}

	private static NoticeImport createJob() {
		return createJob(401L);
	}

	private static NoticeImport createJob(Long id) {
		Instant now = Instant.now();
		NoticeImport job = new NoticeImport(2L, NoticeImport.Status.QUEUED, "request-key", "fingerprint", null, now, now);
		ReflectionTestUtils.setField(job, "id", id);
		return job;
	}

	private static NoticeImportItem item(NoticeImport job, Long id, String noticeNumber, String revision) {
		NoticeImportItem item = new NoticeImportItem(job, id.intValue(), noticeNumber, revision, null, null, null);
		ReflectionTestUtils.setField(item, "id", id);
		return item;
	}
}
