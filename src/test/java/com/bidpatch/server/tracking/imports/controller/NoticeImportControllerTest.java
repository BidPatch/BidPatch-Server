package com.bidpatch.server.tracking.imports.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.service.NoticeImportService;
import com.bidpatch.server.user.security.AuthenticatedUser;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NoticeImportControllerTest {

	@AfterEach
	void clearAuthentication() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void acceptsAnExtensionRequestAndReturnsAStringImportId() throws Exception {
		authenticateAs(17L);
		mvc().perform(post(NoticeImportController.PATH).header("Idempotency-Key", "demo-import-key")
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
		authenticateAs(17L);
		mvc.perform(get(NoticeImportController.PATH + "/42"))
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
		authenticateAs(23L);
		mvc.perform(get(NoticeImportController.PATH + "/42"))
				.andExpect(status().isNotFound());
	}

	private static void authenticateAs(Long userId) {
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(new TestingAuthenticationToken(new AuthenticatedUser(userId, "test-version"), null, "ROLE_USER"));
		SecurityContextHolder.setContext(context);
	}

	private static MockMvc mvc() {
		NoticeImportService service = new NoticeImportService(null, null, null, null) {
			@Override
			public StartResult start(Long userId, String key, List<Candidate> candidates) {
				assertEquals(17L, userId);
				assertEquals("demo-import-key", key);
				assertEquals(List.of(new Candidate("R26BK01503660", "001")), candidates);
				return new StartResult(42L, NoticeImport.Status.QUEUED);
			}

			@Override
			public Optional<ImportResult> find(Long userId, Long importId) {
				if (userId != 17L || importId != 42L) return Optional.empty();
				return Optional.of(new ImportResult(42L, NoticeImport.Status.PARTIAL_FAILED,
						List.of(
								new ItemResult("R26BK01503660", "002", "003", "003",
										NoticeImportItem.Outcome.TRACKED, 7L, null),
								new ItemResult("R26BK01503661", "001", "004", null,
										NoticeImportItem.Outcome.FAILED, 8L, "ORIGINAL_DOWNLOAD_FAILED")),
						new FailureDetails("ORIGINAL_DOWNLOAD_FAILED", "일부 공고 조회 실패", true)));
			}
		};
		return MockMvcBuilders.standaloneSetup(new NoticeImportController(service))
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
	}
}
