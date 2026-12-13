package com.bidpatch.server.analysis.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse.ItemStatus;
import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse.Status;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ReviewAgentClientTest {

	private static final String URL = "http://127.0.0.1:8000/internal/v1/analyses";
	private MockRestServiceServer agentServer;
	private ReviewAgentClient client;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder().baseUrl("http://127.0.0.1:8000");
		agentServer = MockRestServiceServer.bindTo(builder).build();
		client = new ReviewAgentClient(builder.build(), "test-token");
	}

	@AfterEach
	void verifyRequests() {
		agentServer.verify();
	}

	@Test
	void submitsAReviewIdAsAStringWithTheSavedIdempotencyKey() {
		agentServer.expect(requestTo(URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(header("Authorization", "Bearer test-token"))
				.andExpect(header("Idempotency-Key", "analysis:document_review:42:1"))
				.andExpect(content().json("""
						{"type":"DOCUMENT_REVIEW","reviewId":"42"}
						"""))
				.andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON)
						.body("""
								{"analysisId":"anl_123","status":"QUEUED"}
								"""));

		var accepted = client.submit("42", "analysis:document_review:42:1");
		assertEquals("anl_123", accepted.analysisId());
		assertEquals(Status.QUEUED, accepted.status());
	}

	@Test
	void pollsSuccessfulReviewAndPreservesNoticeAndDocumentEvidence() {
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header("Authorization", "Bearer test-token"))
				.andRespond(withSuccess("""
						{"type":"DOCUMENT_REVIEW","analysisId":"anl_123","status":"SUCCEEDED","failure":null,
						 "result":{"reviewId":"42","items":[{"checklistItemId":"51","status":"SATISFIED",
						 "reason":"충족","nextAction":null,
						 "noticeEvidence":[{"noticeVersionId":"27","attachmentId":null,"location":"1쪽","excerpt":"협정서"}],
						 "documentEvidence":[{"documentId":"91","location":"본문 문단 1","excerpt":"단독 입찰"}]}]}}
						""", MediaType.APPLICATION_JSON));

		var response = client.poll("anl_123");
		var item = response.result().items().getFirst();
		assertEquals(Status.SUCCEEDED, response.status());
		assertEquals("42", response.result().reviewId());
		assertEquals("51", item.checklistItemId());
		assertEquals(ItemStatus.SATISFIED, item.status());
		assertEquals("27", item.noticeEvidence().getFirst().noticeVersionId());
		assertEquals("단독 입찰", item.documentEvidence().getFirst().excerpt());
		assertNull(item.nextAction());
	}

	@Test
	void preservesFileFailureDetailFromASuccessfulStatusRequest() {
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withSuccess("""
						{"type":"DOCUMENT_REVIEW","analysisId":"anl_123","status":"FAILED","result":null,
						 "failure":{"code":"DOCUMENT_NOT_FOUND","detail":"제안서.pdf를 다시 업로드해 주세요.","retryable":false}}
						""", MediaType.APPLICATION_JSON));

		var response = client.poll("anl_123");
		assertEquals(Status.FAILED, response.status());
		assertEquals("DOCUMENT_NOT_FOUND", response.failure().code());
		assertEquals("제안서.pdf를 다시 업로드해 주세요.", response.failure().detail());
		assertFalse(response.failure().retryable());
	}

	@Test
	void rejectsMalformedOrMismatchedStatusResponses() {
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withSuccess("""
						{"type":"DOCUMENT_REVIEW","analysisId":"anl_other","status":"RUNNING","result":null,"failure":null}
						""", MediaType.APPLICATION_JSON));
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withSuccess("""
						{"type":"DOCUMENT_REVIEW","analysisId":"anl_123","status":"SUCCEEDED","result":{"reviewId":42,"items":[]}}
						""", MediaType.APPLICATION_JSON));
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withSuccess("""
						{"type":"DOCUMENT_REVIEW","analysisId":"anl_123","status":"SUCCEEDED","result":null}
						""", MediaType.APPLICATION_JSON));

		for (int index = 0; index < 3; index++) {
			var error = assertThrows(ReviewAgentException.class, () -> client.poll("anl_123"));
			assertEquals("INVALID_AGENT_RESPONSE", error.code());
			assertFalse(error.retryable());
		}
	}

	@Test
	void classifiesTransportAndServerErrorsSeparatelyFromRejectedRequests() {
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withException(new SocketTimeoutException("test timeout")));
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		agentServer.expect(requestTo(URL + "/anl_123"))
				.andRespond(withStatus(HttpStatus.UNAUTHORIZED));

		for (int index = 0; index < 3; index++) {
			var error = assertThrows(ReviewAgentException.class, () -> client.poll("anl_123"));
			assertEquals("AGENT_UNAVAILABLE", error.code());
			assertTrue(error.retryable());
		}
		var error = assertThrows(ReviewAgentException.class, () -> client.poll("anl_123"));
		assertEquals("AGENT_REQUEST_REJECTED", error.code());
		assertFalse(error.retryable());
	}

	@Test
	void refusesToSendARequestWithoutTheServiceToken() {
		RestClient.Builder builder = RestClient.builder();
		agentServer = MockRestServiceServer.bindTo(builder).build();
		ReviewAgentClient unconfigured = new ReviewAgentClient(builder.build(), "");

		var error = assertThrows(ReviewAgentException.class, () -> unconfigured.submit("42", "scope:1"));
		assertEquals("AGENT_NOT_CONFIGURED", error.code());
		assertFalse(error.retryable());
	}
}
