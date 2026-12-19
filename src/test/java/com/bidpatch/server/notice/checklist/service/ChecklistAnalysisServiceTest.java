package com.bidpatch.server.notice.checklist.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AnalysisChecklistItem;
import com.bidpatch.server.analysis.dto.AnalysisNoticeEvidence;
import com.bidpatch.server.analysis.dto.AnalysisSubmissionUnit;
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import com.bidpatch.server.analysis.exception.AnalysisResultValidationException;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class ChecklistAnalysisServiceTest {

	private final ChecklistRepository checklistRepository = mock(ChecklistRepository.class);
	private final ChecklistItemRepository checklistItemRepository = mock(ChecklistItemRepository.class);
	private final NoticeAttachmentRepository noticeAttachmentRepository = mock(NoticeAttachmentRepository.class);
	private final AnalysisAttemptRepository analysisAttemptRepository = mock(AnalysisAttemptRepository.class);
	private final ChecklistAnalysisService service = new ChecklistAnalysisService(
			checklistRepository,
			checklistItemRepository,
			noticeAttachmentRepository,
			analysisAttemptRepository
	);

	@Test
	void enqueuesChecklistAndFirstAttemptOnlyForV1AndIdempotently() {
		Instant now = Instant.parse("2026-12-16T09:00:00Z");
		NoticeVersion v1 = version(101L, 1);
		when(checklistRepository.findByNoticeVersion_Id(101L)).thenReturn(Optional.empty());
		when(checklistRepository.save(any(Checklist.class))).thenAnswer(invocation -> {
			Checklist saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 501L);
			return saved;
		});

		service.enqueueInitialChecklist(v1, now);

		ArgumentCaptor<AnalysisAttempt> attemptCaptor = ArgumentCaptor.forClass(AnalysisAttempt.class);
		verify(analysisAttemptRepository).save(attemptCaptor.capture());
		AnalysisAttempt savedAttempt = attemptCaptor.getValue();
		assertThat(savedAttempt.getChecklistId()).isEqualTo(501L);
		assertThat(savedAttempt.getAttemptNumber()).isEqualTo(1);
		assertThat(savedAttempt.getIdempotencyKey()).isEqualTo("analysis:initial_checklist:101:1");
		assertThat(savedAttempt.getStatus()).isEqualTo(AnalysisAttempt.Status.QUEUED);
		assertThat(savedAttempt.getNextRunAt()).isEqualTo(now);
		assertThat(savedAttempt.getExpiresAt()).isEqualTo(now.plus(ChecklistAnalysisService.ATTEMPT_TIMEOUT));

		// V2 is skipped here (handled by REVISION flow later)
		service.enqueueInitialChecklist(version(102L, 2), now);
		verify(checklistRepository, never()).findByNoticeVersion_Id(102L);
	}

	@Test
	@SuppressWarnings("unchecked")
	void validatesAndSavesItemsAndSubmissionUnitsOnValidResult() {
		Instant now = Instant.parse("2026-12-16T09:10:00Z");
		NoticeVersion v1 = version(101L, 1);
		Checklist checklist = Checklist.queued(v1, now.minusSeconds(60));
		ReflectionTestUtils.setField(checklist, "id", 501L);

		NoticeAttachment attachment = new NoticeAttachment(v1, "제안요청서.hwpx", "https://example.test/att", "g2b/att.hwp", "a".repeat(64));
		ReflectionTestUtils.setField(attachment, "id", 201L);
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(101L)).thenReturn(List.of(attachment));
		when(checklistItemRepository.existsByChecklist_Id(501L)).thenReturn(false);

		InitialChecklistAnalysisResult result = new InitialChecklistAnalysisResult(
				"101",
				List.of(new AnalysisChecklistItem(
						"유사 사업 실적 제출",
						"입찰 참가자 공통",
						List.of("실적증명서"),
						"최근 3년 이내 실적 1건 이상",
						Instant.parse("2026-12-24T08:00:00Z"),
						"나라장터 전자제출",
						List.of(new AnalysisNoticeEvidence("101", "201", "표 1 2행", "유사 사업 실적 1건 이상")),
						1,
						null
				)),
				List.of(new AnalysisSubmissionUnit(
						"PROPOSAL",
						"제안서",
						null,
						List.of(new AnalysisNoticeEvidence("101", null, "본문 문단 3", "제안서는 온라인으로 제출한다."))
				))
		);

		service.applyInitialChecklistResult(checklist, result, now);

		ArgumentCaptor<List<ChecklistItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
		verify(checklistItemRepository).saveAll(itemsCaptor.capture());
		assertThat(itemsCaptor.getValue()).hasSize(1);
		assertThat(itemsCaptor.getValue().getFirst().getTitle()).isEqualTo("유사 사업 실적 제출");
		assertThat(itemsCaptor.getValue().getFirst().getEvidence().getFirst().attachmentId()).isEqualTo(201L);
		assertThat(checklist.getStatus()).isEqualTo(Checklist.Status.READY);
		assertThat(checklist.getSubmissionUnits()).hasSize(1);
		assertThat(checklist.getSubmissionUnits().getFirst().unitCode()).isEqualTo(UnitCode.PROPOSAL);
	}

	@Test
	void rejectsUnknownAttachmentIdWrongVersionIdAndInvalidPositions() {
		Instant now = Instant.parse("2026-12-16T09:10:00Z");
		NoticeVersion v1 = version(101L, 1);
		Checklist checklist = Checklist.queued(v1, now);
		ReflectionTestUtils.setField(checklist, "id", 501L);
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(101L)).thenReturn(List.of());
		when(checklistItemRepository.existsByChecklist_Id(501L)).thenReturn(false);

		InitialChecklistAnalysisResult wrongVersion = new InitialChecklistAnalysisResult("999", List.of(), List.of());
		assertThatThrownBy(() -> service.applyInitialChecklistResult(checklist, wrongVersion, now))
				.isInstanceOf(AnalysisResultValidationException.class);

		InitialChecklistAnalysisResult unknownAttachment = new InitialChecklistAnalysisResult(
				"101",
				List.of(new AnalysisChecklistItem(
						"항목", null, List.of(), null, null, null,
						List.of(new AnalysisNoticeEvidence("101", "777", "1쪽", "근거")),
						1, null
				)),
				List.of()
		);
		assertThatThrownBy(() -> service.applyInitialChecklistResult(checklist, unknownAttachment, now))
				.isInstanceOf(AnalysisResultValidationException.class);

		InitialChecklistAnalysisResult duplicateUnit = new InitialChecklistAnalysisResult(
				"101",
				List.of(),
				List.of(
						new AnalysisSubmissionUnit("PRICE_BID", "가격입찰서", null,
								List.of(new AnalysisNoticeEvidence("101", null, "1쪽", "근거"))),
						new AnalysisSubmissionUnit("PRICE_BID", "가격입찰서", null,
								List.of(new AnalysisNoticeEvidence("101", null, "2쪽", "근거")))
				)
		);
		assertThatThrownBy(() -> service.applyInitialChecklistResult(checklist, duplicateUnit, now))
				.isInstanceOf(AnalysisResultValidationException.class);
	}

	private static NoticeVersion version(Long id, int number) {
		Notice notice = new Notice("R26BK01900414", Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
				Instant.parse("2026-12-16T00:00:00Z"), Notice.CollectionStatus.READY, null, null);
		ReflectionTestUtils.setField(notice, "id", 10L);
		NoticeVersion version = new NoticeVersion(notice, number, "000", "등록공고", "테스트 공고",
				"조달청", "강원특별자치도", Instant.parse("2026-12-15T00:00:00Z"), Instant.parse("2026-12-24T08:00:00Z"),
				"https://www.g2b.go.kr", "g2b/body.hwpx", "m".repeat(64), "s".repeat(64),
				Instant.parse("2026-12-16T00:00:00Z"));
		ReflectionTestUtils.setField(version, "id", id);
		return version;
	}
}
