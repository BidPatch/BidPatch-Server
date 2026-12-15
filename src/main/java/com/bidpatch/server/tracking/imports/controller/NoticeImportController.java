package com.bidpatch.server.tracking.imports.controller;

import com.bidpatch.server.tracking.imports.dto.CreateNoticeImportRequest;
import com.bidpatch.server.tracking.imports.dto.CreateNoticeImportResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportResultResponse;
import com.bidpatch.server.tracking.imports.service.NoticeImportException;
import com.bidpatch.server.tracking.imports.service.NoticeImportService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import jakarta.validation.Valid;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping(NoticeImportController.PATH)
class NoticeImportController {

	static final String PATH = "/api/v1/tracked-notice-imports";
	private final NoticeImportService noticeImportService;

	@PostMapping
	ResponseEntity<CreateNoticeImportResponse> createNoticeImport(
			@User UserSummary user,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@Valid @RequestBody CreateNoticeImportRequest request,
			BindingResult validation
	) {
		if (validation.hasErrors()) {
			throw NoticeImportException.invalidRequest();
		}
		CreateNoticeImportResponse response = noticeImportService.createNoticeImport(
				user.userId(), idempotencyKey, request.candidates());
		URI location = URI.create(PATH + "/" + response.importId());
		return ResponseEntity.accepted().location(location).cacheControl(CacheControl.noStore()).body(response);
	}

	@GetMapping("/{importId}")
	ResponseEntity<NoticeImportResultResponse> getNoticeImportResult(
			@User UserSummary user,
			@PathVariable Long importId
	) {
		NoticeImportResultResponse response = noticeImportService.getNoticeImportResult(user.userId(), importId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}
}
