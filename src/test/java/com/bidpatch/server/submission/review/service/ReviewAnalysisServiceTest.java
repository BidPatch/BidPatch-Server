package com.bidpatch.server.submission.review.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AnalysisDocumentEvidence;
import com.bidpatch.server.analysis.dto.AnalysisNoticeEvidence;
import com.bidpatch.server.analysis.dto.AnalysisReviewItem;
import com.bidpatch.server.analysis.dto.DocumentReviewAnalysisResult;
import com.bidpatch.server.analysis.exception.AnalysisResultValidationException;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.repository.ReviewDocumentRepository;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService.StartReviewOutcome;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

class ReviewAnalysisServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-17T06:00:00Z");

	private final TrackedNoticeRepository trackedNoticeRepository = mock(TrackedNoticeRepository.class);
	private final NoticeVersionRepository noticeVersionRepository = mock(NoticeVersionRepository.class);
	private final ChecklistRepository checklistRepository = mock(ChecklistRepository.class);
	private final ChecklistItemRepository checklistItemRepository = mock(ChecklistItemRepository.class);
	private final DocumentRepository documentRepository = mock(DocumentRepository.class);
	private final ReviewRepository reviewRepository = mock(ReviewRepository.class);
	private final ReviewDocumentRepository reviewDocumentRepository = mock(ReviewDocumentRepository.class);
	private final ReviewItemRepository reviewItemRepository = mock(ReviewItemRepository.class);
	private final AnalysisAttemptRepository analysisAttemptRepository = mock(AnalysisAttemptRepository.class);

	private ReviewAnalysisService service;
	private TrackedNotice tracked;
	private NoticeVersion version;
	private Checklist checklist;
	private Document doc1;
	private Document doc2;

	@BeforeEach
	void setUp() {
		service = new ReviewAnalysisService(
				trackedNoticeRepository,
				noticeVersionRepository,
				checklistRepository,
				checklistItemRepository,
				documentRepository,
				reviewRepository,
				reviewDocumentRepository,
				reviewItemRepository,
				analysisAttemptRepository,
				Clock.fixed(NOW, ZoneOffset.UTC)
		);

		Notice notice = new Notice("R26BK01899089", Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
				NOW, Notice.CollectionStatus.READY, null, null);
		ReflectionTestUtils.setField(notice, "id", 10L);
		tracked = new TrackedNotice(1L, 10L, NOW, null);
		ReflectionTestUtils.setField(tracked, "id", 100L);
		version = new NoticeVersion(notice, 1, "000", "네트워크 유지관리", "공고",
				"조달청", "대구시", NOW, NOW.plusSeconds(86400), "https://g2b.go.kr",
				"g2b/body.pdf", "m".repeat(64), "s".repeat(64), NOW);
		ReflectionTestUtils.setField(version, "id", 200L);
		checklist = new Checklist(version, Checklist.Status.READY, null, List.of(), NOW, NOW);
		ReflectionTestUtils.setField(checklist, "id", 300L);

		doc1 = new Document(100L, null, "proposal.pdf", "application/pdf", 1024L,
				"user-documents/100/a.pdf", "k1", "f".repeat(64), NOW, null);
		ReflectionTestUtils.setField(doc1, "id", 401L);
		doc2 = new Document(100L, null, "proof.pdf", "application/pdf", 2048L,
				"user-documents/100/b.pdf", "k2", "g".repeat(64), NOW, null);
		ReflectionTestUtils.setField(doc2, "id", 402L);

		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(100L, 1L))
				.thenReturn(Optional.of(tracked));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L))
				.thenReturn(Optional.of(version));
		when(checklistRepository.findByNoticeVersion_Id(200L)).thenReturn(Optional.of(checklist));
		when(checklistItemRepository.existsByChecklist_Id(300L)).thenReturn(true);
	}

	@Test
	void enqueuesNewReviewWithPinnedDocumentsAndFirstAttempt() {
		when(documentRepository.findCurrentDocumentsOrderByIdAsc(100L)).thenReturn(List.of(doc1, doc2));
		when(reviewRepository.findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(any(), any(), any()))
				.thenReturn(Optional.empty());
		when(reviewRepository.saveAndFlush(any(Review.class))).thenAnswer(invocation -> {
			Review saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 500L);
			return saved;
		});

		StartReviewOutcome outcome = service.enqueueReviewForLatest(1L, 100L);

		assertThat(outcome.alreadyReady()).isFalse();
		assertThat(outcome.response().reviewId()).isEqualTo("500");
		assertThat(outcome.response().noticeVersionId()).isEqualTo("200");
		assertThat(outcome.response().checklistId()).isEqualTo("300");
		assertThat(outcome.response().status()).isEqualTo(Review.Status.QUEUED);

		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<ReviewDocument>> pinnedCaptor = ArgumentCaptor.forClass(List.class);
		verify(reviewDocumentRepository).saveAll(pinnedCaptor.capture());
		assertThat(pinnedCaptor.getValue())
				.extracting(rd -> rd.getId().documentId())
				.containsExactly(401L, 402L);

		ArgumentCaptor<AnalysisAttempt> attemptCaptor = ArgumentCaptor.forClass(AnalysisAttempt.class);
		verify(analysisAttemptRepository).save(attemptCaptor.capture());
		assertThat(attemptCaptor.getValue().getReviewId()).isEqualTo(500L);
		assertThat(attemptCaptor.getValue().getAttemptNumber()).isEqualTo(1);
		assertThat(attemptCaptor.getValue().getIdempotencyKey()).isEqualTo("analysis:document_review:500:1");
	}

	@Test
	void reusesInFlightOrReadyReviewAndRequeuesFailedReview() {
		when(documentRepository.findCurrentDocumentsOrderByIdAsc(100L)).thenReturn(List.of(doc1));
		String hash = ReviewAnalysisService.documentSetHash(List.of(doc1));

		Review running = Review.queued(100L, 300L, hash, NOW);
		running.markRunning(NOW);
		ReflectionTestUtils.setField(running, "id", 501L);
		when(reviewRepository.findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(100L, 300L, hash))
				.thenReturn(Optional.of(running));

		StartReviewOutcome runningOutcome = service.enqueueReviewForLatest(1L, 100L);
		assertThat(runningOutcome.alreadyReady()).isFalse();
		assertThat(runningOutcome.response().status()).isEqualTo(Review.Status.RUNNING);
		verify(analysisAttemptRepository, never()).save(any());

		Review ready = Review.queued(100L, 300L, hash, NOW);
		ready.markReady(NOW);
		ReflectionTestUtils.setField(ready, "id", 502L);
		when(reviewRepository.findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(100L, 300L, hash))
				.thenReturn(Optional.of(ready));

		StartReviewOutcome readyOutcome = service.enqueueReviewForLatest(1L, 100L);
		assertThat(readyOutcome.alreadyReady()).isTrue();
		assertThat(readyOutcome.response().status()).isEqualTo(Review.Status.READY);
		verify(analysisAttemptRepository, never()).save(any());

		Review failed = Review.queued(100L, 300L, hash, NOW);
		failed.markFailed(new FailureDetails("ANALYSIS_FAILED", "error", false), NOW);
		ReflectionTestUtils.setField(failed, "id", 503L);
		AnalysisAttempt previousAttempt = AnalysisAttempt.queuedForReview(503L, 3, NOW, NOW, NOW.plusSeconds(900));
		when(reviewRepository.findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(100L, 300L, hash))
				.thenReturn(Optional.of(failed));
		when(reviewRepository.findByIdForUpdate(503L)).thenReturn(Optional.of(failed));
		when(analysisAttemptRepository.findFirstByReviewIdOrderByAttemptNumberDesc(503L))
				.thenReturn(Optional.of(previousAttempt));

		StartReviewOutcome retryOutcome = service.enqueueReviewForLatest(1L, 100L);
		assertThat(retryOutcome.alreadyReady()).isFalse();
		assertThat(retryOutcome.response().status()).isEqualTo(Review.Status.QUEUED);
		assertThat(failed.getStatus()).isEqualTo(Review.Status.QUEUED);
		assertThat(failed.getFailure()).isNull();
		ArgumentCaptor<AnalysisAttempt> retryCaptor = ArgumentCaptor.forClass(AnalysisAttempt.class);
		verify(analysisAttemptRepository).save(retryCaptor.capture());
		assertThat(retryCaptor.getValue().getAttemptNumber()).isEqualTo(4);
		assertThat(retryCaptor.getValue().getIdempotencyKey()).isEqualTo("analysis:document_review:503:4");
	}

	@Test
	void rejectsWhenChecklistNotReadyOrEmptyOrNoDocuments() {
		when(checklistItemRepository.existsByChecklist_Id(300L)).thenReturn(false);
		assertThatThrownBy(() -> service.enqueueReviewForLatest(1L, 100L))
				.isInstanceOf(ApplicationException.class)
				.satisfies(ex -> {
					ApplicationException re = (ApplicationException) ex;
					assertThat(re.getStatus()).isEqualTo(HttpStatus.CONFLICT);
					assertThat(re.getCode()).isEqualTo("CHECKLIST_NOT_READY");
				});

		when(checklistItemRepository.existsByChecklist_Id(300L)).thenReturn(true);
		when(documentRepository.findCurrentDocumentsOrderByIdAsc(100L)).thenReturn(List.of());
		assertThatThrownBy(() -> service.enqueueReviewForLatest(1L, 100L))
				.isInstanceOf(ApplicationException.class)
				.satisfies(ex -> {
					ApplicationException re = (ApplicationException) ex;
					assertThat(re.getStatus()).isEqualTo(HttpStatus.CONFLICT);
					assertThat(re.getCode()).isEqualTo("NO_UPLOADED_DOCUMENTS");
				});
	}

	@Test
	void appliesValidDocumentReviewIncludingCarriedOverNoticeEvidenceAndNullableNextAction() {
		Review review = Review.queued(100L, 300L, "h".repeat(64), NOW);
		ReflectionTestUtils.setField(review, "id", 600L);

		NoticeEvidence carriedOverEvidence = new NoticeEvidence(199L, 88L, "2쪽 자격요건", "사업자등록증 제출");
		NoticeEvidence currentEvidence = new NoticeEvidence(200L, null, "본문 1쪽", "실적증명서 2건 제출");
		ChecklistItem previousItem = new ChecklistItem(checklist, null, 1, "사업자등록증", null, List.of("사업자등록증"),
				null, null, null, List.of(carriedOverEvidence));
		ReflectionTestUtils.setField(previousItem, "id", 99L);
		ChecklistItem item1 = new ChecklistItem(checklist, previousItem, 1, "사업자등록증", null, List.of("사업자등록증"),
				null, null, null, List.of(carriedOverEvidence));
		ReflectionTestUtils.setField(item1, "id", 701L);
		ChecklistItem item2 = new ChecklistItem(checklist, null, 2, "실적증명서", null, List.of("실적증명서"),
				"2건 이상", null, null, List.of(currentEvidence));
		ReflectionTestUtils.setField(item2, "id", 702L);

		when(checklistRepository.findById(300L)).thenReturn(Optional.of(checklist));
		when(checklistItemRepository.findByChecklist_IdOrderByPositionAsc(300L)).thenReturn(List.of(item1, item2));
		when(reviewDocumentRepository.findDocumentIdsByReviewIdOrderByDocumentIdAsc(600L)).thenReturn(List.of(401L, 402L));

		DocumentReviewAnalysisResult result = new DocumentReviewAnalysisResult(
				"600",
				List.of(
						new AnalysisReviewItem(
								"702", "MISSING", "업로드된 파일에서 실적증명서를 찾지 못했다.", "실적증명서 2건을 추가 업로드하세요.",
								List.of(new AnalysisNoticeEvidence("200", null, "본문 1쪽", "실적증명서 2건 제출")),
								List.of()
						),
						new AnalysisReviewItem(
								"701", "SATISFIED", "사업자등록증이 확인되었다.", null,
								List.of(new AnalysisNoticeEvidence("199", "88", "2쪽 자격요건", "사업자등록증 제출")),
								List.of(new AnalysisDocumentEvidence("401", "1쪽", "사업자등록번호 123-45-67890"))
						)
				)
		);

		service.applyDocumentReviewResult(review, result, NOW);

		assertThat(review.getStatus()).isEqualTo(Review.Status.READY);
		assertThat(review.getCompletedAt()).isEqualTo(NOW);
		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<ReviewItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
		verify(reviewItemRepository).saveAll(itemsCaptor.capture());
		// Saved in checklist position order (701 then 702)
		assertThat(itemsCaptor.getValue())
				.extracting(ReviewItem::getChecklistItemId, ReviewItem::getStatus, ReviewItem::getNextAction)
				.containsExactly(
						org.assertj.core.groups.Tuple.tuple(701L, ReviewItem.Status.SATISFIED, null),
						org.assertj.core.groups.Tuple.tuple(702L, ReviewItem.Status.MISSING, "실적증명서 2건을 추가 업로드하세요.")
				);
	}

	@Test
	void rejectsInvalidDocumentReviewResults() {
		Review review = Review.queued(100L, 300L, "h".repeat(64), NOW);
		ReflectionTestUtils.setField(review, "id", 600L);
		NoticeEvidence evidence = new NoticeEvidence(200L, 20L, "1쪽", "제안서 제출");
		ChecklistItem item = new ChecklistItem(checklist, null, 1, "제안서", null, List.of("제안서"),
				null, null, null, List.of(evidence));
		ReflectionTestUtils.setField(item, "id", 701L);

		when(checklistRepository.findById(300L)).thenReturn(Optional.of(checklist));
		when(checklistItemRepository.findByChecklist_IdOrderByPositionAsc(300L)).thenReturn(List.of(item));
		when(reviewDocumentRepository.findDocumentIdsByReviewIdOrderByDocumentIdAsc(600L)).thenReturn(List.of(401L));

		AnalysisNoticeEvidence validNoticeRef = new AnalysisNoticeEvidence("200", "20", "1쪽", "제안서 제출");
		AnalysisDocumentEvidence validDocRef = new AnalysisDocumentEvidence("401", "1쪽", "제안서 본문");

		// Unpinned document ID
		DocumentReviewAnalysisResult foreignDoc = new DocumentReviewAnalysisResult("600", List.of(
				new AnalysisReviewItem("701", "SATISFIED", "확인", null, List.of(validNoticeRef),
						List.of(new AnalysisDocumentEvidence("999", "1쪽", "다른 문서")))
		));
		assertThatThrownBy(() -> service.applyDocumentReviewResult(review, foreignDoc, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		// Notice evidence not matching stored checklist item
		DocumentReviewAnalysisResult forgedNotice = new DocumentReviewAnalysisResult("600", List.of(
				new AnalysisReviewItem("701", "SATISFIED", "확인", null,
						List.of(new AnalysisNoticeEvidence("200", "20", "1쪽", "위조된 발췌")),
						List.of(validDocRef))
		));
		assertThatThrownBy(() -> service.applyDocumentReviewResult(review, forgedNotice, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		// Missing nextAction for NEEDS_UPDATE
		DocumentReviewAnalysisResult blankAction = new DocumentReviewAnalysisResult("600", List.of(
				new AnalysisReviewItem("701", "NEEDS_UPDATE", "보완 필요", "  ", List.of(validNoticeRef),
						List.of(validDocRef))
		));
		assertThatThrownBy(() -> service.applyDocumentReviewResult(review, blankAction, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		// Missing documentEvidence for SATISFIED
		DocumentReviewAnalysisResult emptyDocEvidence = new DocumentReviewAnalysisResult("600", List.of(
				new AnalysisReviewItem("701", "SATISFIED", "확인", null, List.of(validNoticeRef), List.of())
		));
		assertThatThrownBy(() -> service.applyDocumentReviewResult(review, emptyDocEvidence, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		// Missing checklist item coverage
		DocumentReviewAnalysisResult incomplete = new DocumentReviewAnalysisResult("600", List.of());
		assertThatThrownBy(() -> service.applyDocumentReviewResult(review, incomplete, NOW))
				.isInstanceOf(AnalysisResultValidationException.class);

		verify(reviewItemRepository, never()).saveAll(anyList());
		assertThat(review.getStatus()).isEqualTo(Review.Status.QUEUED);
	}
}
