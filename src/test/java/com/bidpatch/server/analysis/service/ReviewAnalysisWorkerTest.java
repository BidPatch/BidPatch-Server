package com.bidpatch.server.analysis.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bidpatch.server.analysis.client.ReviewAgentClient;
import com.bidpatch.server.analysis.client.ReviewAgentException;
import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse;
import com.bidpatch.server.analysis.repository.ReviewAnalysisStore;
import com.bidpatch.server.analysis.repository.ReviewAnalysisStore.Attempt;
import com.bidpatch.server.shared.domain.FailureDetails;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReviewAnalysisWorkerTest {

	private static final Long REVIEW_ID = 42L;
	private static final String IDEMPOTENCY_KEY = "analysis:document_review:42:1";
	private static final String ANALYSIS_ID = "anl_123";
	private static final Duration POLL_INTERVAL = Duration.ofSeconds(2);
	private final ReviewAgentClient agent = mock(ReviewAgentClient.class);
	private final ReviewAnalysisStore store = mock(ReviewAnalysisStore.class);
	private final ReviewAnalysisWorker worker = new ReviewAnalysisWorker(agent, store, POLL_INTERVAL);

	@Test
	void waitsForApplicationStartupBeforeProcessingScheduledWork() {
		worker.processScheduled();
		verifyNoInteractions(store, agent);

		worker.allowScheduledRuns();
		worker.processScheduled();
		verify(store).due(any(Instant.class));
	}

	@Test
	void retriesSubmissionWithTheSameIdempotencyKeyThenRecordsTheAnalysisId() {
		Attempt queued = dueAttempt(AnalysisAttempt.Status.QUEUED, null, Instant.now().plusSeconds(60));
		when(agent.submit("42", IDEMPOTENCY_KEY))
				.thenThrow(new ReviewAgentException("AGENT_UNAVAILABLE", "일시적인 통신 오류", true))
				.thenReturn(new ReviewAnalysisResponse.Accepted(ANALYSIS_ID, ReviewAnalysisResponse.Status.QUEUED));

		worker.processDue();
		worker.processDue();

		verify(store).reschedule(eq(queued), any(Instant.class));
		verify(agent, times(2)).submit("42", IDEMPOTENCY_KEY);
		var acceptedAt = ArgumentCaptor.forClass(Instant.class);
		var pollAt = ArgumentCaptor.forClass(Instant.class);
		verify(store).accepted(eq(queued), eq(ANALYSIS_ID), acceptedAt.capture(), pollAt.capture());
		assertEquals(acceptedAt.getValue().plus(POLL_INTERVAL), pollAt.getValue());
		verify(agent, never()).poll(any());
	}

	@Test
	void continuesPollingWhenTheAgentIsRunning() {
		Attempt polling = dueAttempt(AnalysisAttempt.Status.POLLING, ANALYSIS_ID, Instant.now().plusSeconds(60));
		when(agent.poll(ANALYSIS_ID)).thenReturn(status(ReviewAnalysisResponse.Status.RUNNING, null, null));

		worker.processDue();

		verify(agent).poll(ANALYSIS_ID);
		verify(store).reschedule(eq(polling), any(Instant.class));
		verify(agent, never()).submit(any(), any());
	}

	@Test
	void completesAnAcceptedReviewWithTheReturnedResult() {
		Attempt polling = dueAttempt(AnalysisAttempt.Status.POLLING, ANALYSIS_ID, Instant.now().plusSeconds(60));
		var result = new ReviewAnalysisResponse.Result("42", List.of());
		when(agent.poll(ANALYSIS_ID)).thenReturn(status(ReviewAnalysisResponse.Status.SUCCEEDED, result, null));

		worker.processDue();

		verify(store).complete(eq(polling), eq(result), any(Instant.class));
		verify(store, never()).fail(any(), any(), any());
	}

	@Test
	void preservesTheFileNameAndMessageFromAnAgentFailure() {
		Attempt polling = dueAttempt(AnalysisAttempt.Status.POLLING, ANALYSIS_ID, Instant.now().plusSeconds(60));
		var failure = new ReviewAnalysisResponse.Failure(
				"DOCUMENT_PARSE_FAILED", "unreadable-proof.docx 검토할 파일을 다시 업로드해 주세요.", false);
		when(agent.poll(ANALYSIS_ID)).thenReturn(status(ReviewAnalysisResponse.Status.FAILED, null, failure));

		worker.processDue();

		verify(store).fail(eq(polling), eq(new FailureDetails(failure.code(), failure.detail(), false)), any(Instant.class));
		verify(store, never()).complete(any(), any(), any());
	}

	@Test
	void expiresAnOverdueAttemptWithoutCallingTheAgent() {
		Attempt polling = dueAttempt(AnalysisAttempt.Status.POLLING, ANALYSIS_ID, Instant.now().minusSeconds(1));

		worker.processDue();

		verifyNoInteractions(agent);
		var failure = ArgumentCaptor.forClass(FailureDetails.class);
		verify(store).fail(eq(polling), failure.capture(), any(Instant.class));
		assertEquals("ANALYSIS_EXPIRED", failure.getValue().code());
	}

	private Attempt dueAttempt(AnalysisAttempt.Status status, String analysisId, Instant expiresAt) {
		var attempt = new Attempt(1L, REVIEW_ID, IDEMPOTENCY_KEY, analysisId, status, expiresAt);
		when(store.due(any(Instant.class))).thenReturn(List.of(attempt));
		return attempt;
	}

	private ReviewAnalysisResponse.StatusResponse status(ReviewAnalysisResponse.Status status,
			ReviewAnalysisResponse.Result result, ReviewAnalysisResponse.Failure failure) {
		return new ReviewAnalysisResponse.StatusResponse(ANALYSIS_ID, "DOCUMENT_REVIEW", status, result, failure);
	}
}
