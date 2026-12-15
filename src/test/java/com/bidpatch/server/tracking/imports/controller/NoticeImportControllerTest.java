package com.bidpatch.server.tracking.imports.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bidpatch.server.shared.exception.GlobalExceptionHandler;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.dto.CreateNoticeImportResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportCandidateRequest;
import com.bidpatch.server.tracking.imports.dto.NoticeImportFailureResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportItemResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportResultResponse;
import com.bidpatch.server.tracking.imports.service.NoticeImportException;
import com.bidpatch.server.tracking.imports.service.NoticeImportService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.service.UserException;
import com.bidpatch.server.user.service.UserService;
import com.bidpatch.server.user.web.UserArgumentResolver;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NoticeImportControllerTest {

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
		UserService userService = mock(UserService.class);
		when(userService.getUserSummary(17L)).thenReturn(new UserSummary("17", "테스터", "tester@example.com"));
		when(userService.getUserSummary(23L)).thenReturn(new UserSummary("23", "다른사용자", "other@example.com"));
		when(userService.getUserSummary(99L)).thenThrow(UserException.authRequired());

		NoticeImportService noticeImportService = new NoticeImportService(null, null, null, null) {
			@Override
			public CreateNoticeImportResponse createNoticeImport(
					Long userId,
					String idempotencyKey,
					List<NoticeImportCandidateRequest> candidates
			) {
				assertEquals(17L, userId);
				assertEquals("demo-import-key", idempotencyKey);
				assertEquals(List.of(new NoticeImportCandidateRequest("R26BK01503660", "001")), candidates);
				return CreateNoticeImportResponse.from(42L, NoticeImport.Status.QUEUED);
			}

			@Override
			public NoticeImportResultResponse getNoticeImportResult(Long userId, Long importId) {
				if (userId != 17L || importId != 42L) {
					throw NoticeImportException.notFound();
				}
				return new NoticeImportResultResponse("42", NoticeImport.Status.PARTIAL_FAILED.name(),
						List.of(
								new NoticeImportItemResponse("R26BK01503660", "003", "002", "003", "003",
										NoticeImportItem.Outcome.TRACKED.name(), "7", null),
								new NoticeImportItemResponse("R26BK01503661", null, "001", "004", null,
										NoticeImportItem.Outcome.FAILED.name(), "8", "ORIGINAL_DOWNLOAD_FAILED")),
						new NoticeImportFailureResponse("ORIGINAL_DOWNLOAD_FAILED", "일부 공고 조회 실패", true));
			}
		};
		return MockMvcBuilders.standaloneSetup(new NoticeImportController(noticeImportService))
				.setCustomArgumentResolvers(new UserArgumentResolver(userService))
				.setControllerAdvice(new GlobalExceptionHandler())
				.build();
	}
}
