package com.bidpatch.server.analysis.client;

import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse.Accepted;
import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse.StatusResponse;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

@Component
public class ReviewAgentClient {

	private static final String ANALYSES_PATH = "/internal/v1/analyses";
	private static final String DOCUMENT_REVIEW = "DOCUMENT_REVIEW";
	private static final JsonMapper WIRE_MAPPER = JsonMapper.builder()
			.withCoercionConfig(LogicalType.Textual, coercion -> coercion
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.build();

	private final RestClient agent;
	private final String serviceToken;

	@Autowired
	public ReviewAgentClient(
			@Value("${bidpatch.agent.url:http://127.0.0.1:8000}") String agentUrl,
			@Value("${bidpatch.agent.service-token:}") String serviceToken,
			@Value("${bidpatch.agent.connect-timeout:2s}") Duration connectTimeout,
			@Value("${bidpatch.agent.read-timeout:5s}") Duration readTimeout
	) {
		this(createClient(agentUrl, connectTimeout, readTimeout), serviceToken);
	}

	ReviewAgentClient(RestClient agent, String serviceToken) {
		this.agent = agent;
		this.serviceToken = serviceToken;
	}

	public Accepted submit(String reviewId, String idempotencyKey) {
		return request(() -> agent.post()
				.uri(ANALYSES_PATH)
				.headers(headers -> headers.setBearerAuth(serviceToken))
				.header("Idempotency-Key", idempotencyKey)
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON)
				.body(new ReviewRequest(DOCUMENT_REVIEW, reviewId))
				.retrieve()
				.toEntity(JsonNode.class), HttpStatus.ACCEPTED, Accepted.class);
	}

	public StatusResponse poll(String analysisId) {
		if (analysisId == null || analysisId.isBlank() || analysisId.equals(".") || analysisId.equals("..")) {
			throw invalidResponse();
		}
		StatusResponse response = request(() -> agent.get()
				.uri(ANALYSES_PATH + "/{analysisId}", analysisId)
				.headers(headers -> headers.setBearerAuth(serviceToken))
				.accept(MediaType.APPLICATION_JSON)
				.retrieve()
				.toEntity(JsonNode.class), HttpStatus.OK, StatusResponse.class);
		if (!analysisId.equals(response.analysisId())) {
			throw invalidResponse();
		}
		return response;
	}

	private <T> T request(Supplier<ResponseEntity<JsonNode>> exchange, HttpStatus expected, Class<T> bodyType) {
		if (serviceToken == null || serviceToken.isBlank()) {
			throw new ReviewAgentException("AGENT_NOT_CONFIGURED", "분석 서버 인증 설정을 확인해 주세요.", false);
		}
		try {
			ResponseEntity<JsonNode> response = exchange.get();
			JsonNode body = response.getBody();
			if (!expected.equals(response.getStatusCode()) || body == null || !body.isObject()) {
				throw invalidResponse();
			}
			return WIRE_MAPPER.convertValue(body, bodyType);
		} catch (RestClientResponseException error) {
			if (error.getStatusCode().is5xxServerError() || error.getStatusCode().value() == 429) {
				throw unavailable();
			}
			throw new ReviewAgentException("AGENT_REQUEST_REJECTED", "분석 서버가 검토 요청을 거절했습니다.", false);
		} catch (ResourceAccessException error) {
			throw unavailable();
		} catch (RestClientException | JacksonException | IllegalArgumentException error) {
			throw invalidResponse();
		}
	}

	private static RestClient createClient(String agentUrl, Duration connectTimeout, Duration readTimeout) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		return RestClient.builder().baseUrl(agentUrl).requestFactory(factory).build();
	}

	private static ReviewAgentException invalidResponse() {
		return new ReviewAgentException("INVALID_AGENT_RESPONSE", "분석 서버 응답을 확인할 수 없습니다.", false);
	}

	private static ReviewAgentException unavailable() {
		return new ReviewAgentException("AGENT_UNAVAILABLE", "분석 서버와 일시적으로 통신할 수 없습니다.", true);
	}

	private record ReviewRequest(String type, String reviewId) {
	}
}
