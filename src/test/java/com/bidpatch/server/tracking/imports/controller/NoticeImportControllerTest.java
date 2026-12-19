package com.bidpatch.server.tracking.imports.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.shared.exception.GlobalExceptionHandler;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.dto.CreateNoticeImportResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportCandidateRequest;
import com.bidpatch.server.tracking.imports.dto.NoticeImportFailureResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportItemResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportResultResponse;
import com.bidpatch.server.tracking.imports.service.NoticeImportService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.service.UserService;
import com.bidpatch.server.user.web.UserArgumentResolver;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NoticeImportControllerTest {

	private static List<String> invalidRequests() {
		return List.of(
				"{}", "{\"candidates\":null}", "{\"candidates\":[]}", "{\"candidates\":[null]}",
				"{\"candidates\":[{}]}", "{\"candidates\":[{\"noticeNumber\":\"\"}]}",
				"{\"candidates\":[{\"noticeNumber\":\"invalid number\"}]}",
				"{\"candidates\":[{\"noticeNumber\":\"R1\",\"officialRevision\":\"\"}]}",
				"{\"candidates\":[{\"noticeNumber\":\"R1\",\"officialRevision\":\"1234\"}]}",
				"{\"candidates\":[{\"noticeNumber\":\"R1\"},{\"noticeNumber\":\"R2\",\"officialRevision\":\"A\"}]}",
				"{\"candidates\":[" + String.join(",", Collections.nCopies(101, "{\"noticeNumber\":\"R1\"}")) + "]}",
				"{\"candidates\":[{\"noticeNumber\":\"" + "a".repeat(65) + "\"}]}");
	}

	@ParameterizedTest(name = "invalid request {index}")
	@MethodSource("invalidRequests")
	void rejectsInvalidCandidatesBeforeCallingTheService(String body) throws Exception {
		NoticeImportService service = mock(NoticeImportService.class);
		mvc(service).perform(post(NoticeImportController.PATH)
				.principal(authenticatedAs(17L))
				.header("Idempotency-Key", "demo-import-key")
				.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.requestId").isNotEmpty());
		verifyNoInteractions(service);
	}

	private static List<String> invalidIdempotencyKeys() {
		return Arrays.asList(null, "", "key with space", "key\n", "키", "a".repeat(256));
	}

	@ParameterizedTest(name = "invalid idempotency key {index}")
	@MethodSource("invalidIdempotencyKeys")
	void rejectsInvalidIdempotencyKeysBeforeCallingTheService(String key) throws Exception {
		NoticeImportService service = mock(NoticeImportService.class);
		MockHttpServletRequestBuilder request = post(NoticeImportController.PATH)
				.principal(authenticatedAs(17L))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"candidates\":[{\"noticeNumber\":\"R26BK01503660\",\"officialRevision\":\"001\"}]}");
		if (key != null) {
			request.header("Idempotency-Key", key);
		}
		mvc(service).perform(request)
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.requestId").isNotEmpty());
		verifyNoInteractions(service);
	}

	@Test
	void enforcesListAndNumberLimitsWhileAllowingOmittedRevision() throws Exception {
		String number = "a-".repeat(32);
		String maxKey = "k".repeat(255);
		String entry = "{\"noticeNumber\":\"" + number + "\"}";
		NoticeImportService service = mock(NoticeImportService.class);
		when(service.createNoticeImport(17L, maxKey,
				Collections.nCopies(100, new NoticeImportCandidateRequest(number, null))))
				.thenReturn(CreateNoticeImportResponse.from(42L, NoticeImport.Status.QUEUED));
		mvc(service).perform(post(NoticeImportController.PATH)
				.principal(authenticatedAs(17L))
				.header("Idempotency-Key", maxKey)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"candidates\":[" + String.join(",", Collections.nCopies(100, entry)) + "]}"))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.importId").value("42"));
	}

	@Test
	void acceptsAnExtensionRequestAndReturnsAStringImportId() throws Exception {
		mvc().perform(post(NoticeImportController.PATH)
				.principal(authenticatedAs(17L))
				.header("Idempotency-Key", "demo-import-key")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"candidates":[{"noticeNumber":"R26BK01503660","officialRevision":"001"}]}
						"""))
				.andExpect(status().isAccepted())
				.andExpect(header().string("Location", "/api/v1/tracked-notice-imports/42"))
				.andExpect(jsonPath("$.importId").isString())
				.andExpect(jsonPath("$.importId").value("42"))
				.andExpect(jsonPath("$.status").value("QUEUED"));
	}

	@Test
	void returnsAnOwnedPartialResultWithAStringTrackedIdAndPublicFailure() throws Exception {
		MockMvc mvc = mvc();
		mvc.perform(get(NoticeImportController.PATH + "/42").principal(authenticatedAs(17L)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PARTIAL_FAILED"))
				.andExpect(jsonPath("$.items[0].officialRevision").value("003"))
				.andExpect(jsonPath("$.items[0].observedRevision").value("002"))
				.andExpect(jsonPath("$.items[0].confirmedRevision").value("003"))
				.andExpect(jsonPath("$.items[0].collectedRevision").value("003"))
				.andExpect(jsonPath("$.items[0].trackedNoticeId").isString())
				.andExpect(jsonPath("$.items[0].trackedNoticeId").value("7"))
				.andExpect(jsonPath("$.items[1].officialRevision").value(nullValue()))
				.andExpect(jsonPath("$.items[1].observedRevision").value("001"))
				.andExpect(jsonPath("$.items[1].confirmedRevision").value("004"))
				.andExpect(jsonPath("$.items[1].collectedRevision").value(nullValue()))
				.andExpect(jsonPath("$.items[1].trackedNoticeId").value("8"))
				.andExpect(jsonPath("$.failure.message").value("일부 공고 조회 실패"));
		mvc.perform(get(NoticeImportController.PATH + "/42").principal(authenticatedAs(23L)))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
	}

	@Test
	void returnsUnauthorizedProblemDetailWhenUserResolvedByAnnotationIsMissing() throws Exception {
		mvc().perform(get(NoticeImportController.PATH + "/42").principal(authenticatedAs(99L)))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string("WWW-Authenticate", "Bearer"))
				.andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
	}

	private static Authentication authenticatedAs(Long userId) {
		TestingAuthenticationToken authentication = new TestingAuthenticationToken(
				new AuthenticatedUser(userId, "test-version"), null, "ROLE_USER");
		authentication.setAuthenticated(true);
		return authentication;
	}

	private static MockMvc mvc() {
		NoticeImportService noticeImportService = mock(NoticeImportService.class);
		when(noticeImportService.createNoticeImport(17L, "demo-import-key",
				List.of(new NoticeImportCandidateRequest("R26BK01503660", "001"))))
				.thenReturn(CreateNoticeImportResponse.from(42L, NoticeImport.Status.QUEUED));
		when(noticeImportService.getNoticeImportResult(23L, 42L)).thenThrow(new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND,
				"가져오기 결과를 찾을 수 없습니다."));
		when(noticeImportService.getNoticeImportResult(17L, 42L)).thenReturn(
				new NoticeImportResultResponse("42", NoticeImport.Status.PARTIAL_FAILED.name(),
						List.of(
								new NoticeImportItemResponse("R26BK01503660", "003", "002", "003", "003",
										NoticeImportItem.Outcome.TRACKED.name(), "7", null),
								new NoticeImportItemResponse("R26BK01503661", null, "001", "004", null,
										NoticeImportItem.Outcome.FAILED.name(), "8", "ORIGINAL_DOWNLOAD_FAILED")),
						new NoticeImportFailureResponse("ORIGINAL_DOWNLOAD_FAILED", "일부 공고 조회 실패", true)));
		return mvc(noticeImportService);
	}

	private static MockMvc mvc(NoticeImportService noticeImportService) {
		UserService userService = mock(UserService.class);
		when(userService.getUserSummary(17L)).thenReturn(new UserSummary("17", "테스터", "tester@example.com", null, true));
		when(userService.getUserSummary(23L)).thenReturn(new UserSummary("23", "다른사용자", "other@example.com", null, true));
		when(userService.getUserSummary(99L)).thenThrow(new ApplicationException(ErrorCode.AUTH_REQUIRED));
		return MockMvcBuilders.standaloneSetup(new NoticeImportController(noticeImportService))
				.setCustomArgumentResolvers(new UserArgumentResolver(userService))
				.setControllerAdvice(new GlobalExceptionHandler())
				.build();
	}
}
