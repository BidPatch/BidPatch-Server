package com.bidpatch.server.analysis.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bidpatch.server.analysis.client.FastApiAnalysisClient.RawResponse;
import com.bidpatch.server.analysis.client.FastApiClientException.Kind;
import com.bidpatch.server.analysis.dto.AcceptedAnalysisResponse;
import com.bidpatch.server.analysis.dto.AnalysisStatusResponse;
import com.bidpatch.server.analysis.dto.DocumentReviewAnalysisResult;
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class FastApiAnalysisClientTest {

	@Test
	void reportsConfiguredOnlyWhenBothUrlAndTokenExist() {
		FastApiAnalysisClient missingUrl = new FastApiAnalysisClient("", "secret", (m, u, t, k, b) -> new RawResponse(200, "{}"));
		FastApiAnalysisClient missingToken = new FastApiAnalysisClient("http://127.0.0.1:8000", "  ", (m, u, t, k, b) -> new RawResponse(200, "{}"));
		FastApiAnalysisClient configured = new FastApiAnalysisClient("http://127.0.0.1:8000/", "secret", (m, u, t, k, b) -> new RawResponse(200, "{}"));

		assertThat(missingUrl.isConfigured()).isFalse();
		assertThat(missingToken.isConfigured()).isFalse();
		assertThat(configured.isConfigured()).isTrue();
	}

	@Test
	void submitsInitialChecklistWithExpectedHeadersAndPayload() {
		AtomicReference<String> capturedMethod = new AtomicReference<>();
		AtomicReference<URI> capturedUri = new AtomicReference<>();
		AtomicReference<String> capturedToken = new AtomicReference<>();
		AtomicReference<String> capturedKey = new AtomicReference<>();
		AtomicReference<String> capturedBody = new AtomicReference<>();

		FastApiAnalysisClient client = new FastApiAnalysisClient("http://127.0.0.1:8000/", "svc-token",
				(method, uri, token, key, body) -> {
					capturedMethod.set(method);
					capturedUri.set(uri);
					capturedToken.set(token);
					capturedKey.set(key);
					capturedBody.set(body);
					return new RawResponse(202, "{\"analysisId\":\"ana_123\",\"status\":\"QUEUED\"}");
				});

		AcceptedAnalysisResponse response = client.submitInitialChecklist(42L, "analysis:initial_checklist:42:1");

		assertThat(response.analysisId()).isEqualTo("ana_123");
		assertThat(response.status()).isEqualTo("QUEUED");
		assertThat(capturedMethod.get()).isEqualTo("POST");
		assertThat(capturedUri.get()).isEqualTo(URI.create("http://127.0.0.1:8000/internal/v1/analyses"));
		assertThat(capturedToken.get()).isEqualTo("svc-token");
		assertThat(capturedKey.get()).isEqualTo("analysis:initial_checklist:42:1");
		assertThat(capturedBody.get()).contains("\"type\":\"INITIAL_CHECKLIST\"").contains("\"noticeVersionId\":\"42\"");
	}

	@Test
	void submitsDocumentReviewAndParsesSucceededResult() {
		AtomicReference<String> capturedKey = new AtomicReference<>();
		AtomicReference<String> capturedBody = new AtomicReference<>();

		FastApiAnalysisClient submitClient = new FastApiAnalysisClient("http://127.0.0.1:8000", "svc-token",
				(method, uri, token, key, body) -> {
					capturedKey.set(key);
					capturedBody.set(body);
					return new RawResponse(202, "{\"analysisId\":\"ana_rev_01\",\"status\":\"QUEUED\"}");
				});

		AcceptedAnalysisResponse accepted = submitClient.submitDocumentReview(77L, "analysis:document_review:77:1");
		assertThat(accepted.analysisId()).isEqualTo("ana_rev_01");
		assertThat(capturedKey.get()).isEqualTo("analysis:document_review:77:1");
		assertThat(capturedBody.get()).contains("\"type\":\"DOCUMENT_REVIEW\"").contains("\"reviewId\":\"77\"");

		String pollBody = """
				{
				  "analysisId": "ana_rev_01",
				  "type": "DOCUMENT_REVIEW",
				  "status": "SUCCEEDED",
				  "result": {
				    "reviewId": "77",
				    "items": [
				      {
				        "checklistItemId": "301",
				        "status": "SATISFIED",
				        "reason": "제출 서류에서 요건을 확인했다.",
				        "nextAction": null,
				        "noticeEvidence": [
				          {"noticeVersionId": "10", "attachmentId": "20", "location": "1쪽", "excerpt": "제안서 제출"}
				        ],
				        "documentEvidence": [
				          {"documentId": "501", "location": "2쪽", "excerpt": "기술제안서 본문"}
				        ]
				      }
				    ]
				  },
				  "failure": null
				}
				""";
		FastApiAnalysisClient pollClient = new FastApiAnalysisClient("http://127.0.0.1:8000", "svc-token",
				(m, u, t, k, b) -> new RawResponse(200, pollBody));
		AnalysisStatusResponse polled = pollClient.getAnalysis("ana_rev_01");
		DocumentReviewAnalysisResult parsed = pollClient.parseDocumentReviewResult(polled.result());

		assertThat(parsed.reviewId()).isEqualTo("77");
		assertThat(parsed.items()).hasSize(1);
		assertThat(parsed.items().getFirst().status()).isEqualTo("SATISFIED");
		assertThat(parsed.items().getFirst().nextAction()).isNull();
		assertThat(parsed.items().getFirst().documentEvidence()).hasSize(1);
		assertThat(parsed.items().getFirst().documentEvidence().getFirst().documentId()).isEqualTo("501");
	}

	@Test
	void classifiesSubmitConflictTransientAndRejectedErrors() {
		FastApiAnalysisClient conflict = new FastApiAnalysisClient("http://127.0.0.1:8000", "tok",
				(m, u, t, k, b) -> new RawResponse(409, "{\"code\":\"IDEMPOTENCY_CONFLICT\"}"));
		assertThatThrownBy(() -> conflict.submitInitialChecklist(1L, "k1"))
				.isInstanceOf(FastApiClientException.class)
				.satisfies(ex -> {
					FastApiClientException fe = (FastApiClientException) ex;
					assertThat(fe.kind()).isEqualTo(Kind.CONFLICT);
					assertThat(fe.retryable()).isFalse();
				});

		FastApiAnalysisClient serverDown = new FastApiAnalysisClient("http://127.0.0.1:8000", "tok",
				(m, u, t, k, b) -> new RawResponse(503, "busy"));
		assertThatThrownBy(() -> serverDown.submitInitialChecklist(1L, "k1"))
				.isInstanceOf(FastApiClientException.class)
				.satisfies(ex -> {
					FastApiClientException fe = (FastApiClientException) ex;
					assertThat(fe.kind()).isEqualTo(Kind.TRANSIENT);
					assertThat(fe.retryable()).isTrue();
				});

		FastApiAnalysisClient networkError = new FastApiAnalysisClient("http://127.0.0.1:8000", "tok",
				(m, u, t, k, b) -> {
					throw new IOException("connection refused");
				});
		assertThatThrownBy(() -> networkError.submitInitialChecklist(1L, "k1"))
				.isInstanceOf(FastApiClientException.class)
				.satisfies(ex -> {
					FastApiClientException fe = (FastApiClientException) ex;
					assertThat(fe.kind()).isEqualTo(Kind.TRANSIENT);
					assertThat(fe.retryable()).isTrue();
				});
	}

	@Test
	void pollsSucceededInitialChecklistAndParsesTypedResult() {
		String body = """
				{
				  "analysisId": "ana_99",
				  "type": "INITIAL_CHECKLIST",
				  "status": "SUCCEEDED",
				  "result": {
				    "noticeVersionId": "10",
				    "checklistItems": [
				      {
				        "title": "제안서 제출",
				        "applicability": "입찰 참가자 공통",
				        "requiredDocuments": ["기술제안서"],
				        "criteria": "PDF 제출",
				        "dueAt": "2026-12-24T08:00:00Z",
				        "submissionMethod": "나라장터 e발주",
				        "evidence": [
				          {"noticeVersionId": "10", "attachmentId": "20", "location": "1쪽", "excerpt": "제안서를 제출한다."}
				        ],
				        "position": 1,
				        "previousItemId": null
				      }
				    ],
				    "submissionUnits": [
				      {
				        "unitCode": "PROPOSAL",
				        "label": "제안서",
				        "applicability": null,
				        "evidence": [
				          {"noticeVersionId": "10", "attachmentId": null, "location": "본문 문단 1", "excerpt": "제안서 제출"}
				        ]
				      }
				    ]
				  },
				  "failure": null
				}
				""";
		FastApiAnalysisClient client = new FastApiAnalysisClient("http://127.0.0.1:8000", "tok",
				(m, u, t, k, b) -> new RawResponse(200, body));

		AnalysisStatusResponse status = client.getAnalysis("ana_99");
		assertThat(status.status()).isEqualTo("SUCCEEDED");
		InitialChecklistAnalysisResult parsed = client.parseInitialChecklistResult(status.result());
		assertThat(parsed.noticeVersionId()).isEqualTo("10");
		assertThat(parsed.checklistItems()).hasSize(1);
		assertThat(parsed.checklistItems().getFirst().title()).isEqualTo("제안서 제출");
		assertThat(parsed.submissionUnits()).hasSize(1);
		assertThat(parsed.submissionUnits().getFirst().unitCode()).isEqualTo("PROPOSAL");
	}

	@Test
	void classifiesPollNotFoundAndInvalidPayload() {
		FastApiAnalysisClient notFound = new FastApiAnalysisClient("http://127.0.0.1:8000", "tok",
				(m, u, t, k, b) -> new RawResponse(404, "{\"detail\":\"not found\"}"));
		assertThatThrownBy(() -> notFound.getAnalysis("ana_missing"))
				.isInstanceOf(FastApiClientException.class)
				.satisfies(ex -> assertThat(((FastApiClientException) ex).kind()).isEqualTo(Kind.NOT_FOUND));

		FastApiAnalysisClient wrongId = new FastApiAnalysisClient("http://127.0.0.1:8000", "tok",
				(m, u, t, k, b) -> new RawResponse(200, "{\"analysisId\":\"other\",\"type\":\"INITIAL_CHECKLIST\",\"status\":\"RUNNING\",\"result\":null,\"failure\":null}"));
		assertThatThrownBy(() -> wrongId.getAnalysis("ana_expected"))
				.isInstanceOf(FastApiClientException.class)
				.satisfies(ex -> assertThat(((FastApiClientException) ex).kind()).isEqualTo(Kind.INVALID_RESPONSE));
	}
}
