package com.bidpatch.server.analysis.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.analysis.client.FastApiAnalysisClient;
import com.bidpatch.server.analysis.client.FastApiClientException;
import com.bidpatch.server.analysis.client.FastApiClientException.Kind;
import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AcceptedAnalysisResponse;
import com.bidpatch.server.analysis.dto.AnalysisStatusResponse;
import com.bidpatch.server.analysis.dto.DocumentReviewAnalysisResult;
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import com.bidpatch.server.analysis.dto.RevisionAnalysisResult;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.change.service.RevisionAnalysisService;
import com.bidpatch.server.notice.change.service.RevisionAnalysisValidationException;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisValidationException;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.dto.StartReviewResponse;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService.StartReviewOutcome;
import com.bidpatch.server.submission.review.service.ReviewAnalysisValidationException;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AnalysisAttemptWorkerTest {

	private static final Instant NOW = Instant.parse("2026-12-16T09:00:00Z");

	private final AnalysisAttemptRepository attemptRepository = mock(AnalysisAttemptRepository.class);
	private final ChecklistRepository checklistRepository = mock(ChecklistRepository.class);
	private final ChecklistAnalysisService checklistAnalysisService = mock(ChecklistAnalysisService.class);
	private final NoticeChangeRepository noticeChangeRepository = mock(NoticeChangeRepository.class);
	private final RevisionAnalysisService revisionAnalysisService = mock(RevisionAnalysisService.class);
	private final ReviewRepository reviewRepository = mock(ReviewRepository.class);
	private final ReviewAnalysisService reviewAnalysisService = mock(ReviewAnalysisService.class);
	private final TrackedNoticeRepository trackedNoticeRepository = mock(TrackedNoticeRepository.class);
	private final NotificationDispatchService notificationDispatchService = mock(NotificationDispatchService.class);
	private final FastApiAnalysisClient client = mock(FastApiAnalysisClient.class);
	private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
	private final JsonMapper mapper = JsonMapper.builder().build();

	private AnalysisAttemptWorker worker;
	private Checklist checklist;
	private Checklist v2Checklist;
	private NoticeChange noticeChange;
	private Review review;

	@BeforeEach
	void setUp() {
		when(txManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
		when(client.isConfigured()).thenReturn(true);
		worker = new AnalysisAttemptWorker(
				attemptRepository,
				checklistRepository,
				checklistAnalysisService,
				noticeChangeRepository,
				revisionAnalysisService,
				reviewRepository,
				reviewAnalysisService,
				trackedNoticeRepository,
				notificationDispatchService,
				client,
				txManager,
				Clock.fixed(NOW, ZoneOffset.UTC)
		);

		Notice notice = new Notice("R26BK01900414", Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
				NOW, Notice.CollectionStatus.READY, null, null);
		ReflectionTestUtils.setField(notice, "id", 1L);
		NoticeVersion version = new NoticeVersion(notice, 1, "000", "등록공고", "공고",
				"조달청", "수요기관", NOW, NOW.plusSeconds(86400), "https://g2b.go.kr",
				"g2b/body.hwpx", "m".repeat(64), "s".repeat(64), NOW);
		ReflectionTestUtils.setField(version, "id", 101L);
		NoticeVersion version2 = new NoticeVersion(notice, 2, "001", "정정공고", "공고 정정",
				"조달청", "수요기관", NOW, NOW.plusSeconds(172800), "https://g2b.go.kr/v2",
				"g2b/body-v2.hwpx", "n".repeat(64), "t".repeat(64), NOW);
		ReflectionTestUtils.setField(version2, "id", 102L);
		checklist = Checklist.queued(version, NOW);
		ReflectionTestUtils.setField(checklist, "id", 501L);
		v2Checklist = Checklist.queued(version2, NOW);
		ReflectionTestUtils.setField(v2Checklist, "id", 502L);
		noticeChange = NoticeChange.queued(version, version2, NOW);
		ReflectionTestUtils.setField(noticeChange, "id", 601L);
		review = Review.queued(201L, 501L, "h".repeat(64), NOW);
		ReflectionTestUtils.setField(review, "id", 701L);
	}

	@Test
	void skipsExecutionWhenClientIsNotConfigured() {
		when(client.isConfigured()).thenReturn(false);

		worker.processNext();

		verify(attemptRepository, never()).findDueAttemptIds(any(), any(), any());
	}

	@Test
	void submitsQueuedAttemptTransitionsToPollingAndMarksChecklistRunning() {
		AnalysisAttempt attempt = queuedAttempt(10L, 1);
		stubClaim(attempt);
		when(client.submitInitialChecklist(101L, "analysis:initial_checklist:101:1"))
				.thenReturn(new AcceptedAnalysisResponse("ana_01", "QUEUED"));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.POLLING);
		assertThat(attempt.getAnalysisId()).isEqualTo("ana_01");
		assertThat(attempt.getNextRunAt()).isEqualTo(NOW.plusSeconds(5));
		assertThat(checklist.getStatus()).isEqualTo(Checklist.Status.RUNNING);
	}

	@Test
	void retriesTransientSubmitFailureWithSameAttemptAndIdempotencyKey() {
		AnalysisAttempt attempt = queuedAttempt(10L, 1);
		stubClaim(attempt);
		when(client.submitInitialChecklist(101L, "analysis:initial_checklist:101:1"))
				.thenThrow(new FastApiClientException(Kind.TRANSIENT, "ANALYSIS_SERVICE_UNAVAILABLE", "down", true));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.QUEUED);
		assertThat(attempt.getAnalysisId()).isNull();
		assertThat(attempt.getPollCount()).isEqualTo(1);
		assertThat(attempt.getNextRunAt()).isEqualTo(NOW.plusSeconds(5));
		verify(attemptRepository, never()).save(any());
	}

	@Test
	void pollsRunningWithExponentialBackoffAndAppliesSucceededResult() {
		AnalysisAttempt attempt = pollingAttempt(10L, 1, "ana_01");
		stubClaim(attempt);
		when(client.getAnalysis("ana_01"))
				.thenReturn(new AnalysisStatusResponse("ana_01", "INITIAL_CHECKLIST", "RUNNING", null, null));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.POLLING);
		assertThat(attempt.getPollCount()).isEqualTo(1);
		assertThat(attempt.getNextRunAt()).isEqualTo(NOW.plusSeconds(5));
		assertThat(AnalysisAttemptWorker.backoffDelay(1)).isEqualTo(Duration.ofSeconds(10));
		assertThat(AnalysisAttemptWorker.backoffDelay(2)).isEqualTo(Duration.ofSeconds(20));
		assertThat(AnalysisAttemptWorker.backoffDelay(3)).isEqualTo(Duration.ofSeconds(30));

		// Now transition to SUCCEEDED
		attempt.leaseUntil(NOW);
		JsonNode resultNode = mapper.readTree("{\"noticeVersionId\":\"101\",\"checklistItems\":[],\"submissionUnits\":[]}");
		InitialChecklistAnalysisResult parsed = new InitialChecklistAnalysisResult("101", List.of(), List.of());
		when(client.getAnalysis("ana_01"))
				.thenReturn(new AnalysisStatusResponse("ana_01", "INITIAL_CHECKLIST", "SUCCEEDED", resultNode, null));
		when(client.parseInitialChecklistResult(resultNode)).thenReturn(parsed);

		worker.processNext();

		verify(checklistAnalysisService).applyInitialChecklistResult(eq(checklist), eq(parsed), eq(NOW));
		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.SUCCEEDED);
		assertThat(attempt.getNextRunAt()).isNull();
	}

	@Test
	void rechecksOnceOnFirst404AndSchedulesNewAttemptOnSecondConsecutive404() {
		AnalysisAttempt attempt = pollingAttempt(10L, 1, "ana_lost");
		stubClaim(attempt);
		when(client.getAnalysis("ana_lost"))
				.thenThrow(new FastApiClientException(Kind.NOT_FOUND, "ANALYSIS_NOT_FOUND", "missing", true));

		// 1st 404: recheck in 5s using same analysisId
		worker.processNext();
		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.POLLING);
		assertThat(attempt.getNotFoundCount()).isEqualTo(1);
		assertThat(attempt.getNextRunAt()).isEqualTo(NOW.plusSeconds(5));
		verify(attemptRepository, never()).save(any());

		// 2nd consecutive 404: fail attempt 1 and enqueue attempt 2 after 30s
		attempt.leaseUntil(NOW);
		worker.processNext();
		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.FAILED);
		ArgumentCaptor<AnalysisAttempt> savedCaptor = ArgumentCaptor.forClass(AnalysisAttempt.class);
		verify(attemptRepository).save(savedCaptor.capture());
		AnalysisAttempt retry = savedCaptor.getValue();
		assertThat(retry.getAttemptNumber()).isEqualTo(2);
		assertThat(retry.getIdempotencyKey()).isEqualTo("analysis:initial_checklist:101:2");
		assertThat(retry.getNextRunAt()).isEqualTo(NOW.plusSeconds(30));
		assertThat(checklist.getStatus()).isEqualTo(Checklist.Status.QUEUED);
	}

	@Test
	void marksChecklistFailedOnNonRetryableFailureOrMaxAttemptsReached() {
		AnalysisAttempt attempt3 = pollingAttempt(12L, 3, "ana_03");
		stubClaim(attempt3);
		FailureDetails retryableFail = new FailureDetails("ANALYSIS_TIMEOUT", "timeout", true);
		when(client.getAnalysis("ana_03"))
				.thenReturn(new AnalysisStatusResponse("ana_03", "INITIAL_CHECKLIST", "FAILED", null, retryableFail));

		worker.processNext();

		assertThat(attempt3.getStatus()).isEqualTo(AnalysisAttempt.Status.FAILED);
		assertThat(checklist.getStatus()).isEqualTo(Checklist.Status.FAILED);
		assertThat(checklist.getFailure()).isEqualTo(retryableFail);
		verify(attemptRepository, never()).save(any());
	}

	@Test
	void marksChecklistFailedImmediatelyWhenResultValidationFails() {
		AnalysisAttempt attempt = pollingAttempt(10L, 1, "ana_bad");
		stubClaim(attempt);
		JsonNode resultNode = mapper.readTree("{\"noticeVersionId\":\"999\",\"checklistItems\":[],\"submissionUnits\":[]}");
		InitialChecklistAnalysisResult parsed = new InitialChecklistAnalysisResult("999", List.of(), List.of());
		when(client.getAnalysis("ana_bad"))
				.thenReturn(new AnalysisStatusResponse("ana_bad", "INITIAL_CHECKLIST", "SUCCEEDED", resultNode, null));
		when(client.parseInitialChecklistResult(resultNode)).thenReturn(parsed);
		doThrow(new ChecklistAnalysisValidationException("버전 불일치"))
				.when(checklistAnalysisService).applyInitialChecklistResult(eq(checklist), eq(parsed), eq(NOW));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.FAILED);
		assertThat(checklist.getStatus()).isEqualTo(Checklist.Status.FAILED);
		assertThat(checklist.getFailure().code()).isEqualTo("ANALYSIS_RESULT_INVALID");
		assertThat(checklist.getFailure().retryable()).isFalse();
		verify(attemptRepository, never()).save(any());
	}

	@Test
	void submitsPollsAndAppliesSucceededDocumentReview() {
		AnalysisAttempt attempt = queuedReviewAttempt(30L, 1);
		stubReviewClaim(attempt);
		when(client.submitDocumentReview(701L, "analysis:document_review:701:1"))
				.thenReturn(new AcceptedAnalysisResponse("ana_rev_01", "QUEUED"));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.POLLING);
		assertThat(attempt.getAnalysisId()).isEqualTo("ana_rev_01");
		assertThat(review.getStatus()).isEqualTo(Review.Status.RUNNING);

		attempt.leaseUntil(NOW);
		JsonNode resultNode = mapper.readTree("{\"reviewId\":\"701\",\"items\":[]}");
		DocumentReviewAnalysisResult parsed = new DocumentReviewAnalysisResult("701", List.of());
		when(client.getAnalysis("ana_rev_01"))
				.thenReturn(new AnalysisStatusResponse("ana_rev_01", "DOCUMENT_REVIEW", "SUCCEEDED", resultNode, null));
		when(client.parseDocumentReviewResult(resultNode)).thenReturn(parsed);

		worker.processNext();

		verify(reviewAnalysisService).applyDocumentReviewResult(eq(review), eq(parsed), eq(NOW));
		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.SUCCEEDED);
		assertThat(attempt.getNextRunAt()).isNull();
	}

	@Test
	void retriesRetryableDocumentReviewFailureAndMarksFailedOnValidationError() {
		AnalysisAttempt attempt1 = pollingReviewAttempt(31L, 1, "ana_rev_retry");
		stubReviewClaim(attempt1);
		FailureDetails transientFail = new FailureDetails("MODEL_UNAVAILABLE", "temporary", true);
		when(client.getAnalysis("ana_rev_retry"))
				.thenReturn(new AnalysisStatusResponse("ana_rev_retry", "DOCUMENT_REVIEW", "FAILED", null, transientFail));

		worker.processNext();

		assertThat(attempt1.getStatus()).isEqualTo(AnalysisAttempt.Status.FAILED);
		assertThat(review.getStatus()).isEqualTo(Review.Status.QUEUED);
		ArgumentCaptor<AnalysisAttempt> savedCaptor = ArgumentCaptor.forClass(AnalysisAttempt.class);
		verify(attemptRepository).save(savedCaptor.capture());
		assertThat(savedCaptor.getValue().getReviewId()).isEqualTo(701L);
		assertThat(savedCaptor.getValue().getAttemptNumber()).isEqualTo(2);
		assertThat(savedCaptor.getValue().getIdempotencyKey()).isEqualTo("analysis:document_review:701:2");

		AnalysisAttempt attempt2 = pollingReviewAttempt(32L, 2, "ana_rev_invalid");
		stubReviewClaim(attempt2);
		JsonNode badNode = mapper.readTree("{\"reviewId\":\"701\",\"items\":[]}");
		DocumentReviewAnalysisResult parsed = new DocumentReviewAnalysisResult("701", List.of());
		when(client.getAnalysis("ana_rev_invalid"))
				.thenReturn(new AnalysisStatusResponse("ana_rev_invalid", "DOCUMENT_REVIEW", "SUCCEEDED", badNode, null));
		when(client.parseDocumentReviewResult(badNode)).thenReturn(parsed);
		doThrow(new ReviewAnalysisValidationException("고정되지 않은 문서 ID"))
				.when(reviewAnalysisService).applyDocumentReviewResult(eq(review), eq(parsed), eq(NOW));

		worker.processNext();

		assertThat(attempt2.getStatus()).isEqualTo(AnalysisAttempt.Status.FAILED);
		assertThat(review.getStatus()).isEqualTo(Review.Status.FAILED);
		assertThat(review.getFailure().code()).isEqualTo("ANALYSIS_RESULT_INVALID");
		assertThat(review.getFailure().retryable()).isFalse();
	}

	@Test
	void marksDocumentReviewFailedWhenResultTypeDoesNotMatch() {
		AnalysisAttempt attempt = pollingReviewAttempt(33L, 1, "ana_wrong_type");
		stubReviewClaim(attempt);
		when(client.getAnalysis("ana_wrong_type"))
				.thenReturn(new AnalysisStatusResponse("ana_wrong_type", "INITIAL_CHECKLIST", "SUCCEEDED", mapper.createObjectNode(), null));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.FAILED);
		assertThat(review.getStatus()).isEqualTo(Review.Status.FAILED);
		assertThat(review.getFailure().code()).isEqualTo("ANALYSIS_RESULT_INVALID");
	}

	@Test
	void defersRevisionSubmitWhilePreviousChecklistIsStillInProgress() {
		AnalysisAttempt attempt = queuedRevisionAttempt(40L, 1);
		stubRevisionClaim(attempt);
		// V1 checklist is still QUEUED
		when(checklistRepository.findByNoticeVersion_Id(101L)).thenReturn(Optional.of(checklist));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.QUEUED);
		assertThat(attempt.getNextRunAt()).isEqualTo(NOW.plusSeconds(15));
		verify(client, never()).submitRevision(any(), any(), any());
	}

	@Test
	void submitsPollsAppliesRevisionAndAutoEnqueuesReviewsAfterCommit() {
		checklist.markReady(List.of(), NOW);
		when(checklistRepository.findByNoticeVersion_Id(101L)).thenReturn(Optional.of(checklist));
		AnalysisAttempt attempt = queuedRevisionAttempt(41L, 1);
		stubRevisionClaim(attempt);
		when(client.submitRevision(101L, 102L, "analysis:revision:102:1"))
				.thenReturn(new AcceptedAnalysisResponse("ana_chg_01", "QUEUED"));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.POLLING);
		assertThat(attempt.getAnalysisId()).isEqualTo("ana_chg_01");
		assertThat(noticeChange.getComparisonStatus()).isEqualTo(NoticeChange.ComparisonStatus.RUNNING);
		assertThat(v2Checklist.getStatus()).isEqualTo(Checklist.Status.RUNNING);

		attempt.leaseUntil(NOW);
		JsonNode resultNode = mapper.readTree(
				"{\"fromVersionId\":\"101\",\"toVersionId\":\"102\",\"changes\":[],\"checklistItems\":[],\"submissionUnits\":[]}");
		RevisionAnalysisResult parsed = new RevisionAnalysisResult("101", "102", List.of(), List.of(), List.of());
		when(client.getAnalysis("ana_chg_01"))
				.thenReturn(new AnalysisStatusResponse("ana_chg_01", "REVISION", "SUCCEEDED", resultNode, null));
		when(client.parseRevisionResult(resultNode)).thenReturn(parsed);
		when(trackedNoticeRepository.findActiveIdsByNoticeId(1L)).thenReturn(List.of(201L, 202L));
		when(reviewAnalysisService.enqueueReviewIfDocumentsExist(201L, 502L, NOW))
				.thenReturn(Optional.of(new StartReviewOutcome(
						new StartReviewResponse("801", "102", "502", Review.Status.QUEUED), false)));
		when(reviewAnalysisService.enqueueReviewIfDocumentsExist(202L, 502L, NOW))
				.thenReturn(Optional.empty());

		worker.processNext();

		verify(revisionAnalysisService).applyRevisionResult(eq(noticeChange), eq(v2Checklist), eq(parsed), eq(NOW));
		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.SUCCEEDED);
		verify(reviewAnalysisService).enqueueReviewIfDocumentsExist(201L, 502L, NOW);
		verify(reviewAnalysisService).enqueueReviewIfDocumentsExist(202L, 502L, NOW);
		verify(notificationDispatchService).notifyRevisionReady(
				1L, 102L, 601L, "001", "공고 정정", 0, 0, Set.of(201L), NOW);
	}

	@Test
	void synchronizesNoticeChangeAndChecklistStatusOnRevisionValidationFailure() {
		AnalysisAttempt attempt = pollingRevisionAttempt(42L, 1, "ana_chg_bad");
		stubRevisionClaim(attempt);
		JsonNode badNode = mapper.readTree(
				"{\"fromVersionId\":\"101\",\"toVersionId\":\"102\",\"changes\":[],\"checklistItems\":[],\"submissionUnits\":[]}");
		RevisionAnalysisResult parsed = new RevisionAnalysisResult("101", "102", List.of(), List.of(), List.of());
		when(client.getAnalysis("ana_chg_bad"))
				.thenReturn(new AnalysisStatusResponse("ana_chg_bad", "REVISION", "SUCCEEDED", badNode, null));
		when(client.parseRevisionResult(badNode)).thenReturn(parsed);
		doThrow(new RevisionAnalysisValidationException("정정 근거 불일치"))
				.when(revisionAnalysisService).applyRevisionResult(eq(noticeChange), eq(v2Checklist), eq(parsed), eq(NOW));

		worker.processNext();

		assertThat(attempt.getStatus()).isEqualTo(AnalysisAttempt.Status.FAILED);
		assertThat(noticeChange.getComparisonStatus()).isEqualTo(NoticeChange.ComparisonStatus.FAILED);
		assertThat(v2Checklist.getStatus()).isEqualTo(Checklist.Status.FAILED);
		assertThat(noticeChange.getFailure().code()).isEqualTo("ANALYSIS_RESULT_INVALID");
		assertThat(v2Checklist.getFailure().code()).isEqualTo("ANALYSIS_RESULT_INVALID");
		verify(reviewAnalysisService, never()).enqueueReviewIfDocumentsExist(any(), any(Long.class), any());
		verify(notificationDispatchService).notifyRevisionFailed(1L, 102L, 601L, 1, "공고 정정", "정정 근거 불일치", NOW);
	}

	private void stubRevisionClaim(AnalysisAttempt attempt) {
		when(attemptRepository.findDueAttemptIds(any(), eq(NOW), any())).thenReturn(List.of(attempt.getId()));
		when(attemptRepository.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
		when(attemptRepository.findFirstByNoticeChangeIdOrderByAttemptNumberDesc(noticeChange.getId()))
				.thenReturn(Optional.of(attempt));
		when(noticeChangeRepository.findByIdForUpdate(noticeChange.getId())).thenReturn(Optional.of(noticeChange));
		when(checklistRepository.findByNoticeVersion_IdForUpdate(102L)).thenReturn(Optional.of(v2Checklist));
	}

	private AnalysisAttempt queuedRevisionAttempt(Long id, int number) {
		AnalysisAttempt attempt = AnalysisAttempt.queuedForRevision(
				noticeChange.getId(), 102L, number, NOW, NOW, NOW.plus(Duration.ofMinutes(15)));
		ReflectionTestUtils.setField(attempt, "id", id);
		return attempt;
	}

	private AnalysisAttempt pollingRevisionAttempt(Long id, int number, String analysisId) {
		AnalysisAttempt attempt = queuedRevisionAttempt(id, number);
		attempt.markSubmitted(analysisId, NOW);
		return attempt;
	}

	private void stubClaim(AnalysisAttempt attempt) {
		when(attemptRepository.findDueAttemptIds(any(), eq(NOW), any())).thenReturn(List.of(attempt.getId()));
		when(attemptRepository.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
		when(attemptRepository.findFirstByChecklistIdOrderByAttemptNumberDesc(checklist.getId()))
				.thenReturn(Optional.of(attempt));
		when(checklistRepository.findByIdForUpdate(checklist.getId())).thenReturn(Optional.of(checklist));
	}

	private void stubReviewClaim(AnalysisAttempt attempt) {
		when(attemptRepository.findDueAttemptIds(any(), eq(NOW), any())).thenReturn(List.of(attempt.getId()));
		when(attemptRepository.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
		when(attemptRepository.findFirstByReviewIdOrderByAttemptNumberDesc(review.getId()))
				.thenReturn(Optional.of(attempt));
		when(reviewRepository.findByIdForUpdate(review.getId())).thenReturn(Optional.of(review));
	}

	private AnalysisAttempt queuedAttempt(Long id, int number) {
		AnalysisAttempt attempt = AnalysisAttempt.queuedForChecklist(
				checklist.getId(), 101L, number, NOW, NOW, NOW.plus(Duration.ofMinutes(15)));
		ReflectionTestUtils.setField(attempt, "id", id);
		return attempt;
	}

	private AnalysisAttempt pollingAttempt(Long id, int number, String analysisId) {
		AnalysisAttempt attempt = queuedAttempt(id, number);
		attempt.markSubmitted(analysisId, NOW);
		return attempt;
	}

	private AnalysisAttempt queuedReviewAttempt(Long id, int number) {
		AnalysisAttempt attempt = AnalysisAttempt.queuedForReview(
				review.getId(), number, NOW, NOW, NOW.plus(Duration.ofMinutes(15)));
		ReflectionTestUtils.setField(attempt, "id", id);
		return attempt;
	}

	private AnalysisAttempt pollingReviewAttempt(Long id, int number, String analysisId) {
		AnalysisAttempt attempt = queuedReviewAttempt(id, number);
		attempt.markSubmitted(analysisId, NOW);
		return attempt;
	}
}
