package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.domain.NoticePublicMetadata;
import com.bidpatch.server.notice.g2b.G2bLookupException;
import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.repository.NoticePublicMetadataRepository;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NoticeImportWorkerTest {

	@TempDir Path storage;
	private final NoticeImportRepository imports = mock(NoticeImportRepository.class);
	private final NoticeImportItemRepository items = mock(NoticeImportItemRepository.class);
	private final NoticeRepository notices = mock(NoticeRepository.class);
	private final NoticePublicMetadataRepository metadata = mock(NoticePublicMetadataRepository.class);
	private final TrackedNoticeRepository tracked = mock(TrackedNoticeRepository.class);
	private final G2bNoticeClient client = mock(G2bNoticeClient.class);

	@Test
	void storesVerifiedOfficialMetadataAndTracksAnActiveNotice() throws Exception {
		NoticeImport job = createJob();
		NoticeImportItem item = item(job, 1L, "R26BK01503660", "001");
		G2bNoticeSnapshot snapshot = new G2bNoticeSnapshot(item.getNoticeNumber(), Notice.ProcurementRoute.SERVICE,
				"004", "Official title", "정정공고", "Agency", "Demand agency", Instant.parse("2026-06-01T00:00:00Z"),
				Instant.parse("2026-07-01T00:00:00Z"), "https://www.g2b.go.kr/", "{\"bidNtceOrd\":\"004\"}", Notice.Status.ACTIVE);
		when(client.lookupLatest(item.getNoticeNumber(), "001")).thenReturn(Optional.of(snapshot));
		doAnswer(call -> {
			Notice notice = call.getArgument(0);
			ReflectionTestUtils.setField(notice, "id", 55L);
			return notice;
		}).when(notices).saveAndFlush(any(Notice.class));
		doAnswer(call -> {
			TrackedNotice track = call.getArgument(0);
			ReflectionTestUtils.setField(track, "id", 78L);
			return track;
		}).when(tracked).save(any(TrackedNotice.class));

		worker(job, List.of(item)).processNext();

		assertThat(job.getStatus()).isEqualTo(NoticeImport.Status.COMPLETED);
		assertThat(item.getOfficialRevision()).isEqualTo("001");
		assertThat(item.getOutcome()).isEqualTo(NoticeImportItem.Outcome.TRACKED);
		assertThat(item.getTrackedNoticeId()).isEqualTo(78L);
		ArgumentCaptor<Notice> notice = ArgumentCaptor.forClass(Notice.class);
		verify(notices).saveAndFlush(notice.capture());
		assertThat(notice.getValue().getCollectionStatus()).isEqualTo(Notice.CollectionStatus.QUEUED);
		assertThat(notice.getValue().getLastContentVerifiedAt()).isNull();
		ArgumentCaptor<NoticePublicMetadata> stored = ArgumentCaptor.forClass(NoticePublicMetadata.class);
		verify(metadata).save(stored.capture());
		assertThat(stored.getValue().getOfficialRevision()).isEqualTo("004");
		assertThat(stored.getValue().getTitle()).isEqualTo("Official title");
		assertThat(Files.readString(storage.resolve(stored.getValue().getPayloadRef())))
				.isEqualTo(snapshot.sourceMetadataJson());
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
		verifyNoInteractions(notices, metadata, tracked);
	}

	@Test
	void idempotentStartReturnsAnExistingJobAndRejectsDifferentCandidates() {
		EntityManager entities = mock(EntityManager.class);
		when(entities.find(User.class, 2L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(mock(User.class));
		when(client.isConfigured()).thenReturn(true);
		when(imports.findByUserIdAndIdempotencyKey(2L, "request-key")).thenReturn(Optional.empty());
		ArgumentCaptor<NoticeImport> created = ArgumentCaptor.forClass(NoticeImport.class);
		doAnswer(call -> {
			NoticeImport job = call.getArgument(0);
			ReflectionTestUtils.setField(job, "id", 401L);
			return job;
		}).when(imports).save(any(NoticeImport.class));
		NoticeImportService service = new NoticeImportService(imports, items, entities, client);
		List<NoticeImportService.Candidate> candidates = List.of(new NoticeImportService.Candidate("R26BK01503660", "001"));
		assertThat(service.start(2L, "request-key", candidates).importId()).isEqualTo(401L);
		verify(imports).save(created.capture());
		when(imports.findByUserIdAndIdempotencyKey(2L, "request-key")).thenReturn(Optional.of(created.getValue()));
		assertThat(service.start(2L, "request-key", candidates).importId()).isEqualTo(401L);
		assertThatThrownBy(() -> service.start(2L, "request-key",
				List.of(new NoticeImportService.Candidate("R26BK01503660", "002"))))
				.isInstanceOf(NoticeImportService.IdempotencyConflictException.class);
		verify(imports).save(any(NoticeImport.class));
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
		return new NoticeImportWorker(imports, items, notices, metadata, tracked, client,
				new NoticeMetadataReceipts(storage.toString()), manager);
	}

	private static NoticeImport createJob() {
		Instant now = Instant.now();
		NoticeImport job = new NoticeImport(2L, NoticeImport.Status.QUEUED, "request-key", "fingerprint", null, now, now);
		ReflectionTestUtils.setField(job, "id", 401L);
		return job;
	}

	private static NoticeImportItem item(NoticeImport job, Long id, String noticeNumber, String revision) {
		NoticeImportItem item = new NoticeImportItem(job, id.intValue(), noticeNumber, revision, null, null, null);
		ReflectionTestUtils.setField(item, "id", id);
		return item;
	}
}
