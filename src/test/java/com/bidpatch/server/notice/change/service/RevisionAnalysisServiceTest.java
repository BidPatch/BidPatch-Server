package com.bidpatch.server.notice.change.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AnalysisChecklistItem;
import com.bidpatch.server.analysis.dto.AnalysisNoticeEvidence;
import com.bidpatch.server.analysis.dto.AnalysisRevisionChange;
import com.bidpatch.server.analysis.dto.AnalysisSubmissionUnit;
import com.bidpatch.server.analysis.dto.RevisionAnalysisResult;
import com.bidpatch.server.analysis.exception.AnalysisResultValidationException;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.change.domain.ChangeItem;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class RevisionAnalysisServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-18T05:00:00Z");

	private final NoticeChangeRepository noticeChangeRepository = mock(NoticeChangeRepository.class);
	private final ChecklistRepository checklistRepository = mock(ChecklistRepository.class);
	private final ChecklistItemRepository checklistItemRepository = mock(ChecklistItemRepository.class);
	private final NoticeAttachmentRepository noticeAttachmentRepository = mock(NoticeAttachmentRepository.class);
	private final AnalysisAttemptRepository analysisAttemptRepository = mock(AnalysisAttemptRepository.class);

	private RevisionAnalysisService service;
	private Notice notice;
	private NoticeVersion v1;
	private NoticeVersion v2;
	private NoticeVersion v3;
	private Checklist v2Checklist;
	private Checklist v3Checklist;
	private ChecklistItem prevItem1;
	private ChecklistItem prevItem2;
	private NoticeChange changeV2ToV3;

	@BeforeEach
	void setUp() {
		service = new RevisionAnalysisService(
				noticeChangeRepository,
				checklistRepository,
				checklistItemRepository,
				noticeAttachmentRepository,
				analysisAttemptRepository
		);

		notice = new Notice("R26BK01899089", Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
				NOW, Notice.CollectionStatus.READY, null, null);
		ReflectionTestUtils.setField(notice, "id", 1L);
		v1 = newVersion(10L, 1, "000");
		v2 = newVersion(11L, 2, "001");
		v3 = newVersion(12L, 3, "002");

		v2Checklist = Checklist.queued(v2, NOW);
		ReflectionTestUtils.setField(v2Checklist, "id", 200L);
		v2Checklist.markReady(List.of(), NOW);

		prevItem1 = new ChecklistItem(
				v2Checklist,
				null,
				1,
				"유사 사업 실적 제출",
				"입찰 참가자 공통",
				List.of("실적증명서"),
				"1건 이상",
				null,
				"나라장터",
				List.of(new NoticeEvidence(10L, 100L, "3쪽", "실적증명서 1건 이상"))
		);
		ReflectionTestUtils.setField(prevItem1, "id", 501L);

		prevItem2 = new ChecklistItem(
				v2Checklist,
				null,
				2,
				"현장설명회 참석 확인서",
				"입찰 참가자 공통",
				List.of("참석확인서"),
				"필수 참석",
				null,
				"방문",
				List.of(new NoticeEvidence(10L, 100L, "5쪽", "현장설명회 필수 참석"))
		);
		ReflectionTestUtils.setField(prevItem2, "id", 502L);

		v3Checklist = Checklist.queued(v3, NOW);
		ReflectionTestUtils.setField(v3Checklist, "id", 300L);
		changeV2ToV3 = NoticeChange.queued(v2, v3, NOW);
		ReflectionTestUtils.setField(changeV2ToV3, "id", 900L);
	}

	@Test
	void enqueueRevisionCreatesChecklistNoticeChangeAndFirstAttemptInOneTransaction() {
		when(noticeChangeRepository.findByToVersion_Id(11L)).thenReturn(Optional.empty());
		when(checklistRepository.findByNoticeVersion_Id(11L)).thenReturn(Optional.empty());
		when(checklistRepository.save(any(Checklist.class))).thenAnswer(inv -> {
			Checklist saved = inv.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 200L);
			return saved;
		});
		when(noticeChangeRepository.save(any(NoticeChange.class))).thenAnswer(inv -> {
			NoticeChange saved = inv.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 800L);
			return saved;
		});

		service.enqueueRevision(v1, v2, NOW);

		verify(checklistRepository).save(any(Checklist.class));
		verify(noticeChangeRepository).save(any(NoticeChange.class));
		ArgumentCaptor<AnalysisAttempt> attemptCaptor = ArgumentCaptor.forClass(AnalysisAttempt.class);
		verify(analysisAttemptRepository).save(attemptCaptor.capture());
		AnalysisAttempt savedAttempt = attemptCaptor.getValue();
		assertThat(savedAttempt.getNoticeChangeId()).isEqualTo(800L);
		assertThat(savedAttempt.getChecklistId()).isNull();
		assertThat(savedAttempt.getReviewId()).isNull();
		assertThat(savedAttempt.getAttemptNumber()).isEqualTo(1);
		assertThat(savedAttempt.getIdempotencyKey()).isEqualTo("analysis:revision:11:1");
	}

	@Test
	void applyRevisionResultAcceptsCarriedOverV1EvidenceAndMapsNewPositionsToSavedIds() {
		NoticeAttachment v2Att = attachment(110L, v2);
		NoticeAttachment v3Att = attachment(120L, v3);
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(11L)).thenReturn(List.of(v2Att));
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(12L)).thenReturn(List.of(v3Att));
		when(checklistRepository.findByNoticeVersion_Id(11L)).thenReturn(Optional.of(v2Checklist));
		when(checklistItemRepository.findByChecklist_IdOrderByPositionAsc(200L))
				.thenReturn(List.of(prevItem1, prevItem2));
		when(checklistItemRepository.existsByChecklist_Id(300L)).thenReturn(false);
		when(checklistItemRepository.saveAllAndFlush(anyList())).thenAnswer(inv -> {
			List<ChecklistItem> items = inv.getArgument(0);
			long nextId = 601L;
			for (ChecklistItem item : items) {
				ReflectionTestUtils.setField(item, "id", nextId++);
			}
			return items;
		});

		RevisionAnalysisResult result = new RevisionAnalysisResult(
				"11",
				"12",
				List.of(
						new AnalysisRevisionChange(
								"REQUIREMENT",
								"UPDATED",
								"유사 사업 실적 요구 건수가 1건에서 2건으로 상향됐다.",
								// Carried-over V1 evidence stored on prevItem1
								List.of(new AnalysisNoticeEvidence("10", "100", "3쪽", "실적증명서 1건 이상")),
								List.of(new AnalysisNoticeEvidence("12", "120", "3쪽", "실적증명서 2건 이상")),
								List.of("501"),
								List.of(1)
						),
						new AnalysisRevisionChange(
								"DOCUMENT",
								"REMOVED",
								"현장설명회 참석 확인서 제출 의무가 폐지됐다.",
								List.of(new AnalysisNoticeEvidence("10", "100", "5쪽", "현장설명회 필수 참석")),
								List.of(new AnalysisNoticeEvidence("12", null, "정정공고문 1쪽", "현장설명회 생략")),
								List.of("502"),
								List.of()
						),
						new AnalysisRevisionChange(
								"ELIGIBILITY",
								"ADDED",
								"정보보호 인증 요건이 추가됐다.",
								List.of(),
								List.of(new AnalysisNoticeEvidence("12", "120", "4쪽", "ISO 27001 인증서")),
								List.of(),
								List.of(2)
						)
				),
				List.of(
						new AnalysisChecklistItem(
								"유사 사업 실적 제출",
								"입찰 참가자 공통",
								List.of("실적증명서"),
								"2건 이상",
								null,
								"나라장터",
								List.of(new AnalysisNoticeEvidence("12", "120", "3쪽", "실적증명서 2건 이상")),
								1,
								"501"
						),
						new AnalysisChecklistItem(
								"정보보호 인증 제출",
								"입찰 참가자 공통",
								List.of("ISO 27001 인증서"),
								"유효기간 이내",
								null,
								"나라장터",
								List.of(new AnalysisNoticeEvidence("12", "120", "4쪽", "ISO 27001 인증서")),
								2,
								null
						)
				),
				List.of(
						new AnalysisSubmissionUnit(
								"PRICE_BID",
								"가격입찰서",
								null,
								// Partial correction referencing fromVersion submission unit evidence
								List.of(new AnalysisNoticeEvidence("11", null, "공고문 1쪽", "가격입찰서 전자제출"))
						)
				)
		);

		service.applyRevisionResult(changeV2ToV3, v3Checklist, result, NOW);

		assertThat(v3Checklist.getStatus()).isEqualTo(Checklist.Status.READY);
		assertThat(v3Checklist.getSubmissionUnits()).hasSize(1);
		assertThat(v3Checklist.getSubmissionUnits().getFirst().unitCode()).isEqualTo(UnitCode.PRICE_BID);
		assertThat(changeV2ToV3.getComparisonStatus()).isEqualTo(NoticeChange.ComparisonStatus.READY);
		assertThat(changeV2ToV3.getChanges()).hasSize(3);
		assertThat(changeV2ToV3.getChanges().get(0).checklistItemIds().before()).containsExactly(501L);
		assertThat(changeV2ToV3.getChanges().get(0).checklistItemIds().after()).containsExactly(601L);
		assertThat(changeV2ToV3.getChanges().get(1).kind()).isEqualTo(ChangeItem.Kind.REMOVED);
		assertThat(changeV2ToV3.getChanges().get(1).checklistItemIds().after()).isEmpty();
		assertThat(changeV2ToV3.getChanges().get(2).category()).isEqualTo(ChangeItem.Category.ELIGIBILITY);
		assertThat(changeV2ToV3.getChanges().get(2).checklistItemIds().after()).containsExactly(602L);
	}

	@Test
	void applyRevisionResultRejectsForgedEvidenceDuplicatePreviousIdsAndInvalidChangeLinks() {
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(11L)).thenReturn(List.of());
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(12L)).thenReturn(List.of());
		when(checklistRepository.findByNoticeVersion_Id(11L)).thenReturn(Optional.of(v2Checklist));
		when(checklistItemRepository.findByChecklist_IdOrderByPositionAsc(200L)).thenReturn(List.of(prevItem1));

		// Forged afterEvidence pointing to wrong version
		RevisionAnalysisResult badAfterEvidence = new RevisionAnalysisResult(
				"11",
				"12",
				List.of(new AnalysisRevisionChange(
						"GENERAL",
						"ADDED",
						"요약",
						List.of(),
						List.of(new AnalysisNoticeEvidence("11", null, "1쪽", "잘못된 버전")),
						List.of(),
						List.of()
				)),
				List.of(),
				List.of()
		);
		assertThatThrownBy(() -> service.applyRevisionResult(changeV2ToV3, v3Checklist, badAfterEvidence, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		// ADDED with non-empty previousItemIds
		RevisionAnalysisResult addedWithPrev = new RevisionAnalysisResult(
				"11",
				"12",
				List.of(new AnalysisRevisionChange(
						"REQUIREMENT",
						"ADDED",
						"요약",
						List.of(),
						List.of(new AnalysisNoticeEvidence("12", null, "1쪽", "신규")),
						List.of("501"),
						List.of()
				)),
				List.of(),
				List.of()
		);
		assertThatThrownBy(() -> service.applyRevisionResult(changeV2ToV3, v3Checklist, addedWithPrev, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		// Duplicate previousItemId across two checklist items
		RevisionAnalysisResult dupPrevItem = new RevisionAnalysisResult(
				"11",
				"12",
				List.of(),
				List.of(
						new AnalysisChecklistItem("항목 1", null, List.of("서류"), null, null, null,
								List.of(new AnalysisNoticeEvidence("12", null, "1쪽", "근거1")), 1, "501"),
						new AnalysisChecklistItem("항목 2", null, List.of("서류"), null, null, null,
								List.of(new AnalysisNoticeEvidence("12", null, "2쪽", "근거2")), 2, "501")
				),
				List.of()
		);
		assertThatThrownBy(() -> service.applyRevisionResult(changeV2ToV3, v3Checklist, dupPrevItem, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		verify(checklistItemRepository, never()).saveAllAndFlush(anyList());
	}

	private NoticeVersion newVersion(Long id, int number, String officialRevision) {
		NoticeVersion version = new NoticeVersion(
				notice, number, officialRevision, "일반용역", "공고 V" + number,
				"조달청", "수요기관", NOW, NOW.plusSeconds(86400),
				"https://example.test/" + number, "g2b/body-" + number + ".pdf",
				"m".repeat(64), "s".repeat(64), NOW
		);
		ReflectionTestUtils.setField(version, "id", id);
		return version;
	}

	private NoticeAttachment attachment(Long id, NoticeVersion version) {
		NoticeAttachment att = new NoticeAttachment(version, "att.pdf", "https://example.test/att", "g2b/att.pdf", "a".repeat(64));
		ReflectionTestUtils.setField(att, "id", id);
		return att;
	}
}
