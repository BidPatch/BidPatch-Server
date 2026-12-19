package com.bidpatch.server.notice.change.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService.CheckOutcome;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class NoticeRevisionMonitorServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");
	private static final String NUMBER = "R26BK01899089";

	private final NoticeRepository noticeRepository = mock(NoticeRepository.class);
	private final NoticeVersionRepository noticeVersionRepository = mock(NoticeVersionRepository.class);
	private final NoticeAttachmentRepository noticeAttachmentRepository = mock(NoticeAttachmentRepository.class);
	private final G2bNoticeClient g2bNoticeClient = mock(G2bNoticeClient.class);
	private final NoticeOriginalCollector collector = mock(NoticeOriginalCollector.class);
	private final ChecklistAnalysisService checklistAnalysisService = mock(ChecklistAnalysisService.class);
	private final RevisionAnalysisService revisionAnalysisService = mock(RevisionAnalysisService.class);
	private final NotificationDispatchService notificationDispatchService = mock(NotificationDispatchService.class);
	private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

	private NoticeRevisionMonitorService service;
	private Notice notice;
	private NoticeVersion v1;

	@BeforeEach
	void setUp() {
		when(txManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
		when(g2bNoticeClient.isConfigured()).thenReturn(true);
		service = new NoticeRevisionMonitorService(
				noticeRepository,
				noticeVersionRepository,
				noticeAttachmentRepository,
				g2bNoticeClient,
				collector,
				checklistAnalysisService,
				revisionAnalysisService,
				notificationDispatchService,
				txManager,
				Clock.fixed(NOW, ZoneOffset.UTC),
				true
		);

		notice = new Notice(NUMBER, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
				NOW.minus(Duration.ofHours(12)), Notice.CollectionStatus.READY, null,
				NOW.minus(Duration.ofDays(1)));
		ReflectionTestUtils.setField(notice, "id", 10L);

		String metaJson = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"000\"}";
		v1 = new NoticeVersion(
				notice, 1, "000", "등록공고", "공고 V1",
				"조달청", "수요기관", NOW.minus(Duration.ofDays(2)), NOW.plus(Duration.ofDays(5)),
				"https://www.g2b.go.kr/1", "g2b/v1.pdf",
				NoticeOriginalCollector.metadataHash(metaJson), "snap-v1", NOW.minus(Duration.ofDays(2))
		);
		ReflectionTestUtils.setField(v1, "id", 100L);
	}

	@Test
	void skipsDownloadWhenRevisionAndMetadataMatchWithinVerificationWindow() {
		String metaJson = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"000\"}";
		G2bNoticeSnapshot unchanged = snapshot("000", metaJson, Notice.Status.ACTIVE);
		when(noticeRepository.findById(10L)).thenReturn(Optional.of(notice));
		when(noticeRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L)).thenReturn(Optional.of(v1));
		when(g2bNoticeClient.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000"))
				.thenReturn(Optional.of(unchanged));

		CheckOutcome outcome = service.checkNotice(10L);

		assertThat(outcome).isEqualTo(CheckOutcome.NO_CHANGE);
		assertThat(notice.getLastStatusCheckedAt()).isEqualTo(NOW);
		verifyNoInteractions(collector, revisionAnalysisService);
	}

	@Test
	void forcesContentVerificationAfterSevenDaysAndUpdatesVerifiedTimestampWhenUnchanged() {
		ReflectionTestUtils.setField(notice, "lastContentVerifiedAt", NOW.minus(Duration.ofDays(8)));
		String metaJson = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"000\"}";
		G2bNoticeSnapshot sameMeta = snapshot("000", metaJson, Notice.Status.ACTIVE);
		CollectedOriginals sameOriginals = new CollectedOriginals(
				"g2b/v1.pdf", NoticeOriginalCollector.metadataHash(metaJson), "snap-v1", List.of());

		when(noticeRepository.findById(10L)).thenReturn(Optional.of(notice));
		when(noticeRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L)).thenReturn(Optional.of(v1));
		when(g2bNoticeClient.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000"))
				.thenReturn(Optional.of(sameMeta));
		when(collector.collect(sameMeta)).thenReturn(sameOriginals);

		CheckOutcome outcome = service.checkNotice(10L);

		assertThat(outcome).isEqualTo(CheckOutcome.CONTENT_VERIFIED_UNCHANGED);
		assertThat(notice.getLastContentVerifiedAt()).isEqualTo(NOW);
		verify(noticeVersionRepository, never()).save(any());
		verifyNoInteractions(revisionAnalysisService);
	}

	@Test
	void reverifiesUrgentNoticeContentAfter24HoursButSkipsWithin24Hours() {
		String metaJson = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"000\"}";
		NoticeVersion urgentV1 = new NoticeVersion(
				notice, 1, "000", "등록공고", "마감임박 공고",
				"조달청", "수요기관", NOW.minus(Duration.ofDays(2)), NOW.plus(Duration.ofHours(12)),
				"https://www.g2b.go.kr/1", "g2b/v1.pdf",
				NoticeOriginalCollector.metadataHash(metaJson), "snap-v1", NOW.minus(Duration.ofDays(2))
		);
		ReflectionTestUtils.setField(urgentV1, "id", 105L);
		G2bNoticeSnapshot sameMeta = snapshot("000", metaJson, Notice.Status.ACTIVE);
		CollectedOriginals sameOriginals = new CollectedOriginals(
				"g2b/v1.pdf", NoticeOriginalCollector.metadataHash(metaJson), "snap-v1", List.of());

		when(noticeRepository.findById(10L)).thenReturn(Optional.of(notice));
		when(noticeRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L))
				.thenReturn(Optional.of(urgentV1));
		when(g2bNoticeClient.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000"))
				.thenReturn(Optional.of(sameMeta));
		when(collector.collect(sameMeta)).thenReturn(sameOriginals);

		// Verified 2h ago -> skip physical download even though deadline is within 24h
		ReflectionTestUtils.setField(notice, "lastContentVerifiedAt", NOW.minus(Duration.ofHours(2)));
		assertThat(service.checkNotice(10L)).isEqualTo(CheckOutcome.NO_CHANGE);
		verify(collector, never()).collect(any());

		// Verified 25h ago -> re-verify physical files
		ReflectionTestUtils.setField(notice, "lastContentVerifiedAt", NOW.minus(Duration.ofHours(25)));
		assertThat(service.checkNotice(10L)).isEqualTo(CheckOutcome.CONTENT_VERIFIED_UNCHANGED);
		verify(collector).collect(sameMeta);
	}

	@Test
	void savesNewVersionAndEnqueuesRevisionWhenOfficialRevisionChanges() {
		String metaJsonV2 = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"001\"}";
		G2bNoticeSnapshot revised = snapshot("001", metaJsonV2, Notice.Status.ACTIVE);
		CollectedOriginals v2Originals = new CollectedOriginals(
				"g2b/v2.pdf",
				NoticeOriginalCollector.metadataHash(metaJsonV2),
				"snap-v2",
				List.of(new CollectedAttachment("정정공고문.pdf", "https://www.g2b.go.kr/v2.pdf", "g2b/v2.pdf", "h".repeat(64),
						"공고서", 1))
		);

		when(noticeRepository.findById(10L)).thenReturn(Optional.of(notice));
		when(noticeRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L)).thenReturn(Optional.of(v1));
		when(g2bNoticeClient.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000"))
				.thenReturn(Optional.of(revised));
		when(collector.collect(revised)).thenReturn(v2Originals);
		when(noticeVersionRepository.save(any(NoticeVersion.class))).thenAnswer(inv -> {
			NoticeVersion saved = inv.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 101L);
			return saved;
		});

		CheckOutcome outcome = service.checkNotice(10L);

		assertThat(outcome).isEqualTo(CheckOutcome.NEW_VERSION_SAVED);
		ArgumentCaptor<NoticeVersion> versionCaptor = ArgumentCaptor.forClass(NoticeVersion.class);
		verify(noticeVersionRepository).save(versionCaptor.capture());
		NoticeVersion savedV2 = versionCaptor.getValue();
		assertThat(savedV2.getVersionNumber()).isEqualTo(2);
		assertThat(savedV2.getOfficialRevision()).isEqualTo("001");
		verify(revisionAnalysisService).enqueueRevision(eq(v1), eq(savedV2), eq(NOW));
		assertThat(notice.getLastContentVerifiedAt()).isEqualTo(NOW);
	}

	@Test
	void refreshesTheVersionFingerprintWhenOnlyLookupFieldsChangeSoTheNextCheckSkipsDownloading() {
		String changedMeta = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"000\",\"chgDt\":\"2026-12-17 09:00:00\"}";
		G2bNoticeSnapshot touched = snapshot("000", changedMeta, Notice.Status.ACTIVE);
		CollectedOriginals sameFiles = new CollectedOriginals(
				"g2b/v1.pdf", NoticeOriginalCollector.metadataHash(changedMeta), "snap-v1", List.of());
		when(noticeRepository.findById(10L)).thenReturn(Optional.of(notice));
		when(noticeRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L)).thenReturn(Optional.of(v1));
		when(g2bNoticeClient.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000"))
				.thenReturn(Optional.of(touched));
		when(collector.collect(touched)).thenReturn(sameFiles);

		assertThat(service.checkNotice(10L)).isEqualTo(CheckOutcome.CONTENT_VERIFIED_UNCHANGED);
		assertThat(v1.getSourceMetadataHash()).isEqualTo(NoticeOriginalCollector.metadataHash(changedMeta));
		assertThat(v1.getSnapshotHash()).isEqualTo("snap-v1");
		assertThat(v1.getDocumentRef()).isEqualTo("g2b/v1.pdf");
		verify(noticeVersionRepository, never()).save(any());

		assertThat(service.checkNotice(10L)).isEqualTo(CheckOutcome.NO_CHANGE);
		verify(collector, times(1)).collect(any());
		verifyNoInteractions(revisionAnalysisService);
	}

	@Test
	@SuppressWarnings("unchecked")
	void savesANewVersionOfTheSameRevisionWhenAnAttachmentIsAdded() {
		ReflectionTestUtils.setField(notice, "lastContentVerifiedAt", NOW.minus(Duration.ofDays(8)));
		String metaJson = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"000\"}";
		G2bNoticeSnapshot sameMeta = snapshot("000", metaJson, Notice.Status.ACTIVE);
		CollectedOriginals moreFiles = new CollectedOriginals(
				"g2b/v1.pdf",
				NoticeOriginalCollector.metadataHash(metaJson),
				"snap-v1-with-11th",
				List.of(
						new CollectedAttachment("입찰공고문.pdf", "https://www.g2b.go.kr/f/1", "g2b/v1.pdf",
								"a".repeat(64), "공고서", 1),
						new CollectedAttachment("첨부11.pdf", "https://www.g2b.go.kr/f/11", "g2b/11.pdf",
								"b".repeat(64), "기타문서", 11)));
		when(noticeRepository.findById(10L)).thenReturn(Optional.of(notice));
		when(noticeRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L)).thenReturn(Optional.of(v1));
		when(g2bNoticeClient.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000"))
				.thenReturn(Optional.of(sameMeta));
		when(collector.collect(sameMeta)).thenReturn(moreFiles);
		when(noticeVersionRepository.save(any(NoticeVersion.class))).thenAnswer(inv -> inv.getArgument(0));

		assertThat(service.checkNotice(10L)).isEqualTo(CheckOutcome.NEW_VERSION_SAVED);

		ArgumentCaptor<NoticeVersion> versionCaptor = ArgumentCaptor.forClass(NoticeVersion.class);
		verify(noticeVersionRepository).save(versionCaptor.capture());
		NoticeVersion savedV2 = versionCaptor.getValue();
		assertThat(savedV2.getVersionNumber()).isEqualTo(2);
		assertThat(savedV2.getOfficialRevision()).isEqualTo("000");
		verify(revisionAnalysisService).enqueueRevision(eq(v1), eq(savedV2), eq(NOW));
		ArgumentCaptor<List<NoticeAttachment>> attachmentsCaptor = ArgumentCaptor.forClass(List.class);
		verify(noticeAttachmentRepository).saveAll(attachmentsCaptor.capture());
		assertThat(attachmentsCaptor.getValue())
				.extracting(NoticeAttachment::getDocumentKind, NoticeAttachment::getSourceSequence)
				.containsExactly(tuple("공고서", 1), tuple("기타문서", 11));
	}

	@Test
	void preservesExistingVersionAndStatusOnLookupOrCollectionFailure() {
		Instant previousCheckedAt = notice.getLastStatusCheckedAt();
		when(noticeRepository.findById(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L)).thenReturn(Optional.of(v1));
		when(g2bNoticeClient.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000"))
				.thenThrow(new G2bLookupException(G2bLookupException.Reason.UPSTREAM_UNAVAILABLE));

		assertThat(service.checkNotice(10L)).isEqualTo(CheckOutcome.LOOKUP_FAILED);
		assertThat(notice.getStatus()).isEqualTo(Notice.Status.ACTIVE);
		assertThat(notice.getLastStatusCheckedAt()).isEqualTo(previousCheckedAt);
		assertThat(notice.getCollectionStatus()).isEqualTo(Notice.CollectionStatus.READY);

		String metaJsonV2 = "{\"bidNtceNo\":\"" + NUMBER + "\",\"bidNtceOrd\":\"001\"}";
		G2bNoticeSnapshot revised = snapshot("001", metaJsonV2, Notice.Status.ACTIVE);
		doReturn(Optional.of(revised))
				.when(g2bNoticeClient)
				.lookupLatest(NUMBER, Notice.ProcurementRoute.SERVICE, "000");
		when(collector.collect(revised))
				.thenThrow(new NoticeCollectionException("NOTICE_ORIGINAL_UNAVAILABLE", "down", true));

		assertThat(service.checkNotice(10L)).isEqualTo(CheckOutcome.COLLECTION_FAILED);
		assertThat(notice.getCollectionStatus()).isEqualTo(Notice.CollectionStatus.READY);
		verify(noticeVersionRepository, never()).save(any());
	}

	private static G2bNoticeSnapshot snapshot(String revision, String metaJson, Notice.Status status) {
		return new G2bNoticeSnapshot(
				NUMBER,
				Notice.ProcurementRoute.SERVICE,
				revision,
				"공고 " + revision,
				"정정공고",
				"조달청",
				"수요기관",
				NOW.minus(Duration.ofHours(1)),
				NOW.plus(Duration.ofDays(5)),
				"https://www.g2b.go.kr/" + revision,
				metaJson,
				status
		);
	}
}
