package com.bidpatch.server.analysis.client;

import com.bidpatch.server.analysis.dto.AcceptedAnalysisResponse;
import com.bidpatch.server.analysis.dto.AnalysisStatusResponse;
import com.bidpatch.server.analysis.dto.DocumentReviewAnalysisResult;
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import com.bidpatch.server.analysis.dto.RevisionAnalysisResult;
import com.bidpatch.server.analysis.dto.SubmitDocumentReviewRequest;
import com.bidpatch.server.analysis.dto.SubmitInitialChecklistRequest;
import com.bidpatch.server.analysis.dto.SubmitRevisionRequest;
import com.bidpatch.server.analysis.exception.FastApiClientException.Kind;
import com.bidpatch.server.analysis.exception.FastApiClientException;
import com.bidpatch.server.shared.domain.FailureDetails;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class FastApiAnalysisClient {

	private static final String ANALYSES_PATH = "/internal/v1/analyses";
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
	private static final Set<String> VALID_STATUSES = Set.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED");

	private final String baseUrl;
	private final String serviceToken;
	private final JsonMapper mapper;
	private final Transport transport;

	@Autowired
	public FastApiAnalysisClient(
			@Value("${BIDPATCH_AGENT_BASE_URL:}") String baseUrl,
			@Value("${BIDPATCH_AGENT_SERVICE_TOKEN:}") String serviceToken
	) {
		this(baseUrl, serviceToken, jdkTransport());
	}

	FastApiAnalysisClient(String baseUrl, String serviceToken, Transport transport) {
		this.baseUrl = normalizeBaseUrl(baseUrl);
		this.serviceToken = serviceToken == null ? "" : serviceToken.strip();
		this.mapper = JsonMapper.builder().build();
		this.transport = transport;
	}

	public boolean isConfigured() {
		return !baseUrl.isEmpty() && !serviceToken.isEmpty();
	}

	public AcceptedAnalysisResponse submitInitialChecklist(Long noticeVersionId, String idempotencyKey) {
		return submitAnalysis(SubmitInitialChecklistRequest.forVersion(noticeVersionId), idempotencyKey);
	}

	public AcceptedAnalysisResponse submitDocumentReview(Long reviewId, String idempotencyKey) {
		return submitAnalysis(SubmitDocumentReviewRequest.forReview(reviewId), idempotencyKey);
	}

	public AcceptedAnalysisResponse submitRevision(Long fromVersionId, Long toVersionId, String idempotencyKey) {
		return submitAnalysis(SubmitRevisionRequest.forVersions(fromVersionId, toVersionId), idempotencyKey);
	}

	private AcceptedAnalysisResponse submitAnalysis(Object requestPayload, String idempotencyKey) {
		requireConfigured();
		URI uri = URI.create(baseUrl + ANALYSES_PATH);
		String body = writeJson(requestPayload);
		RawResponse response = send("POST", uri, idempotencyKey, body);

		if (response.status() == 202) {
			AcceptedAnalysisResponse accepted = readJson(response.body(), AcceptedAnalysisResponse.class,
					"AI 분석 접수 응답 형식이 올바르지 않습니다.");
			if (accepted == null || accepted.analysisId() == null || accepted.analysisId().isBlank()) {
				throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESPONSE_INVALID",
						"AI 분석 접수 응답에 analysisId가 없습니다.", false);
			}
			return accepted;
		}
		if (response.status() == 409) {
			throw new FastApiClientException(Kind.CONFLICT, "IDEMPOTENCY_CONFLICT",
					"같은 Idempotency-Key로 다른 분석 요청이 접수되었습니다.", false);
		}
		if (response.status() >= 500 || response.status() == 429) {
			throw new FastApiClientException(Kind.TRANSIENT, "ANALYSIS_SERVICE_UNAVAILABLE",
					"AI 분석 서비스가 일시적으로 응답하지 않습니다. (HTTP " + response.status() + ")", true);
		}
		throw new FastApiClientException(Kind.REJECTED, "ANALYSIS_SUBMISSION_REJECTED",
				"AI 분석 요청이 거절되었습니다. (HTTP " + response.status() + ")", false);
	}

	public AnalysisStatusResponse getAnalysis(String analysisId) {
		requireConfigured();
		String encodedId = URLEncoder.encode(analysisId, StandardCharsets.UTF_8);
		URI uri = URI.create(baseUrl + ANALYSES_PATH + "/" + encodedId);
		RawResponse response = send("GET", uri, null, null);

		if (response.status() == 200) {
			AnalysisStatusResponse statusResponse = readJson(response.body(), AnalysisStatusResponse.class,
					"AI 분석 상태 응답 형식이 올바르지 않습니다.");
			validateStatusResponse(analysisId, statusResponse);
			return statusResponse;
		}
		if (response.status() == 404) {
			throw new FastApiClientException(Kind.NOT_FOUND, "ANALYSIS_NOT_FOUND",
					"AI 분석 작업을 찾을 수 없습니다.", true);
		}
		if (response.status() >= 500 || response.status() == 429) {
			throw new FastApiClientException(Kind.TRANSIENT, "ANALYSIS_SERVICE_UNAVAILABLE",
					"AI 분석 상태 조회가 일시적으로 실패했습니다. (HTTP " + response.status() + ")", true);
		}
		throw new FastApiClientException(Kind.REJECTED, "ANALYSIS_POLL_REJECTED",
				"AI 분석 상태 조회가 거절되었습니다. (HTTP " + response.status() + ")", false);
	}

	public InitialChecklistAnalysisResult parseInitialChecklistResult(JsonNode resultNode) {
		return parseResult(resultNode, InitialChecklistAnalysisResult.class, "체크리스트");
	}

	public DocumentReviewAnalysisResult parseDocumentReviewResult(JsonNode resultNode) {
		return parseResult(resultNode, DocumentReviewAnalysisResult.class, "서류 검토");
	}

	public RevisionAnalysisResult parseRevisionResult(JsonNode resultNode) {
		return parseResult(resultNode, RevisionAnalysisResult.class, "정정 비교");
	}

	private <T> T parseResult(JsonNode resultNode, Class<T> resultType, String label) {
		if (resultNode == null || resultNode.isNull() || !resultNode.isObject()) {
			throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESULT_INVALID",
					label + " 분석 결과가 비어 있습니다.", false);
		}
		try {
			T parsed = mapper.treeToValue(resultNode, resultType);
			if (parsed == null) {
				throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESULT_INVALID",
						label + " 분석 결과를 해석할 수 없습니다.", false);
			}
			return parsed;
		} catch (JacksonException exception) {
			throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESULT_INVALID",
					label + " 분석 결과 형식이 올바르지 않습니다.", false, exception);
		}
	}

	private void validateStatusResponse(String expectedAnalysisId, AnalysisStatusResponse response) {
		if (response == null
				|| response.analysisId() == null
				|| !expectedAnalysisId.equals(response.analysisId())
				|| response.status() == null
				|| !VALID_STATUSES.contains(response.status())) {
			throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESPONSE_INVALID",
					"AI 분석 상태 응답이 계약과 일치하지 않습니다.", false);
		}
		if ("FAILED".equals(response.status())) {
			FailureDetails failure = response.failure();
			if (failure == null || failure.code() == null || failure.code().isBlank()) {
				throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESPONSE_INVALID",
						"실패한 분석 응답에 실패 코드가 없습니다.", false);
			}
		}
	}

	private void requireConfigured() {
		if (!isConfigured()) {
			throw new FastApiClientException(Kind.REJECTED, "ANALYSIS_SERVICE_NOT_CONFIGURED",
					"AI 분석 서비스 주소 또는 인증 토큰이 설정되지 않았습니다.", false);
		}
	}

	private RawResponse send(String method, URI uri, String idempotencyKey, String body) {
		try {
			return transport.send(method, uri, serviceToken, idempotencyKey, body);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new FastApiClientException(Kind.TRANSIENT, "ANALYSIS_SERVICE_INTERRUPTED",
					"AI 분석 서비스 통신이 중단되었습니다.", true, exception);
		} catch (IOException exception) {
			throw new FastApiClientException(Kind.TRANSIENT, "ANALYSIS_SERVICE_UNAVAILABLE",
					"AI 분석 서비스에 연결할 수 없습니다.", true, exception);
		}
	}

	private String writeJson(Object value) {
		try {
			return mapper.writeValueAsString(value);
		} catch (JacksonException exception) {
			throw new IllegalStateException("Failed to serialize FastAPI request", exception);
		}
	}

	private <T> T readJson(String body, Class<T> type, String errorMessage) {
		if (body == null || body.isBlank()) {
			throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESPONSE_INVALID", errorMessage, false);
		}
		try {
			return mapper.readValue(body, type);
		} catch (JacksonException exception) {
			throw new FastApiClientException(Kind.INVALID_RESPONSE, "ANALYSIS_RESPONSE_INVALID",
					errorMessage, false, exception);
		}
	}

	private static String normalizeBaseUrl(String raw) {
		if (raw == null) {
			return "";
		}
		String trimmed = raw.strip();
		while (trimmed.endsWith("/")) {
			trimmed = trimmed.substring(0, trimmed.length() - 1);
		}
		return trimmed;
	}

	private static Transport jdkTransport() {
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(CONNECT_TIMEOUT)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		return (method, uri, token, idempotencyKey, body) -> {
			HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
					.timeout(REQUEST_TIMEOUT)
					.header("Authorization", "Bearer " + token)
					.header("Accept", "application/json");
			if ("POST".equals(method)) {
				builder.header("Content-Type", "application/json");
				if (idempotencyKey != null) {
					builder.header("Idempotency-Key", idempotencyKey);
				}
				builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
			} else {
				builder.GET();
			}
			HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			return new RawResponse(response.statusCode(), response.body());
		};
	}

	@FunctionalInterface
	interface Transport {
		RawResponse send(String method, URI uri, String serviceToken, String idempotencyKey, String body)
				throws IOException, InterruptedException;
	}

	record RawResponse(int status, String body) {
	}
}
