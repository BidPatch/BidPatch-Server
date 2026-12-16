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
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisValidationException;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.shared.domain.FailureDetails;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AnalysisAttemptWorkerTest {

	private static final Instant NOW = Instant.parse("2026-12-16T09:00:00Z");

	private final AnalysisAttemptRepository attemptRepository = mock(AnalysisAttemptRepository.class);
	private final ChecklistRepository checklistRepository = mock(ChecklistRepository.class);
	private final ChecklistAnalysisService checklistAnalysisService = mock(ChecklistAnalysisService.class);
	private final FastApiAnalysisClient client = mock(FastApiAnalysisClient.class);
	private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
	private final JsonMapper mapper = JsonMapper.builder().build();

	private AnalysisAttemptWorker worker;
	private Checklist checklist;

	@BeforeEach
	void setUp() {
		when(txManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
		when(client.isConfigured()).thenReturn(true);
		worker = new AnalysisAttemptWorker(
				attemptRepository,
				checklistRepository,
				checklistAnalysisService,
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
		checklist = Checklist.queued(version, NOW);
		ReflectionTestUtils.setField(checklist, "id", 501L);
	}

	@Test
	void skipsExecutionWhenClientIsNotConfigured() {
		when(client.isConfigured()).thenReturn(false);

		worker.processNext();

		verify(attemptRepository, never()).findDueChecklistIds(any(), any(), any());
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

	private void stubClaim(AnalysisAttempt attempt) {
		when(attemptRepository.findDueChecklistIds(any(), eq(NOW), any())).thenReturn(List.of(attempt.getId()));
		when(attemptRepository.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
		when(attemptRepository.findFirstByChecklistIdOrderByAttemptNumberDesc(checklist.getId()))
				.thenReturn(Optional.of(attempt));
		when(checklistRepository.findByIdForUpdate(checklist.getId())).thenReturn(Optional.of(checklist));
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
}
