package com.bidpatch.server.tracking.imports.controller;

import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.imports.service.NoticeImportService;
import com.bidpatch.server.tracking.imports.service.NoticeImportService.Candidate;
import com.bidpatch.server.tracking.imports.service.NoticeImportService.ImportResult;
import com.bidpatch.server.tracking.imports.service.NoticeImportService.ItemResult;
import com.bidpatch.server.tracking.imports.service.NoticeImportService.StartResult;
import com.bidpatch.server.user.security.AuthenticatedUser;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(NoticeImportController.PATH)
class NoticeImportController {

	static final String PATH = "/api/v1/tracked-notice-imports";
	private final NoticeImportService service;

	NoticeImportController(NoticeImportService service) {
		this.service = service;
	}

	@PostMapping
	ResponseEntity<Accepted> start(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestHeader(value = "Idempotency-Key", required = false) String key,
			@RequestBody ImportRequest request) {
		StartResult result = service.start(user.userId(), key, request.candidates());
		URI location = URI.create(PATH + "/" + result.importId());
		return ResponseEntity.accepted().location(location).cacheControl(CacheControl.noStore())
				.body(new Accepted(result.importId().toString(), result.status().name()));
	}

	@GetMapping("/{importId}")
	ResponseEntity<ImportResponse> result(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long importId) {
		ImportResult result = service.find(user.userId(), importId).orElseThrow(ResourceNotFoundException::new);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ImportResponse.from(result));
	}

	@ExceptionHandler({NoticeImportService.InvalidRequestException.class, HttpMessageNotReadableException.class})
	ResponseEntity<ProblemDetail> invalidRequest() {
		return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "공고번호, 차수와 가져오기 요청 키를 확인해 주세요.");
	}

	@ExceptionHandler(NoticeImportService.IdempotencyConflictException.class)
	ResponseEntity<ProblemDetail> duplicateKey() {
		return problem(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT", "같은 요청 키에 다른 공고 목록을 보낼 수 없습니다.");
	}

	@ExceptionHandler(NoticeImportService.UserNotFoundException.class)
	ResponseEntity<ProblemDetail> invalidUser() {
		return problem(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "BidPatch에 다시 로그인해 주세요.");
	}

	@ExceptionHandler(ResourceNotFoundException.class)
	ResponseEntity<ProblemDetail> notFound() {
		return problem(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "가져오기 결과를 찾을 수 없습니다.");
	}

	@ExceptionHandler(NoticeImportService.UnavailableException.class)
	ResponseEntity<ProblemDetail> providerUnavailable() {
		return problem(HttpStatus.SERVICE_UNAVAILABLE, "G2B_NOT_CONFIGURED", "조달청 OpenAPI 인증키를 서버에 설정해 주세요.");
	}

	@ExceptionHandler(DataAccessException.class)
	ResponseEntity<ProblemDetail> temporarilyUnavailable() {
		return problem(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "잠시 후 다시 시도해 주세요.");
	}

	private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String text) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, text);
		problem.setProperty("code", code);
		problem.setProperty("requestId", UUID.randomUUID().toString());
		return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(problem);
	}

	record ImportRequest(List<Candidate> candidates) {}

	record Accepted(String importId, String status) {}

	record ImportResponse(String importId, String status, List<ImportItem> items, ImportFailure failure) {
		static ImportResponse from(ImportResult result) {
			List<ImportItem> items = result.items() == null ? null : result.items().stream().map(ImportItem::from).toList();
			return new ImportResponse(result.importId().toString(), result.status().name(), items,
					ImportFailure.from(result.failure()));
		}
	}

	record ImportItem(String noticeNumber, String officialRevision, String observedRevision, String confirmedRevision,
			String collectedRevision, String outcome, String trackedNoticeId, String reasonCode) {
		static ImportItem from(ItemResult item) {
			return new ImportItem(item.noticeNumber(), item.collectedRevision(), item.observedRevision(),
					item.confirmedRevision(), item.collectedRevision(), item.outcome().name(),
					item.trackedNoticeId() == null ? null : item.trackedNoticeId().toString(), item.reasonCode());
		}
	}

	record ImportFailure(String code, String message, boolean retryable) {
		static ImportFailure from(FailureDetails failure) {
			return failure == null ? null : new ImportFailure(failure.code(), failure.detail(), failure.retryable());
		}
	}

	private static final class ResourceNotFoundException extends RuntimeException {}
}
