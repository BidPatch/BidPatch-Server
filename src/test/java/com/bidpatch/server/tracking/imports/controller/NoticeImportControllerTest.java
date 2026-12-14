package com.bidpatch.server.tracking.imports.controller;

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
import com.bidpatch.server.user.security.User;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

class NoticeImportControllerTest {

	@Test
	void acceptsAnExtensionRequestAndReturnsAStringImportId() throws Exception {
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
		mvc().perform(get(NoticeImportController.PATH + "/42"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PARTIAL_FAILED"))
				.andExpect(jsonPath("$.items[0].officialRevision").value("001"))
				.andExpect(jsonPath("$.items[0].trackedNoticeId").isString())
				.andExpect(jsonPath("$.items[0].trackedNoticeId").value("7"))
				.andExpect(jsonPath("$.failure.message").value("일부 공고 조회 실패"));
		mvc().perform(get(NoticeImportController.PATH + "/42").header("X-Test-User", "23"))
				.andExpect(status().isNotFound());
	}

	private static MockMvc mvc() {
		var service = new NoticeImportService(null, null, null, null) {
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
						List.of(new ItemResult("R26BK01503660", "001", NoticeImportItem.Outcome.TRACKED, 7L, null)),
						new FailureDetails("PARTIAL_FAILED", "일부 공고 조회 실패", true)));
			}
		};
		var testPrincipal = new HandlerMethodArgumentResolver() {
			@Override
			public boolean supportsParameter(MethodParameter parameter) {
				return parameter.hasParameterAnnotation(User.class);
			}

			@Override
			public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
					NativeWebRequest request, WebDataBinderFactory binderFactory) {
				var selected = request.getHeader("X-Test-User");
				return new AuthenticatedUser(selected == null ? 17L : Long.valueOf(selected));
			}
		};
		return MockMvcBuilders.standaloneSetup(new NoticeImportController(service))
				.setCustomArgumentResolvers(testPrincipal).build();
	}
}
