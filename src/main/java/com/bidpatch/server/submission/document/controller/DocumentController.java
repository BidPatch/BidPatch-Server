package com.bidpatch.server.submission.document.controller;

import com.bidpatch.server.submission.document.dto.DocumentPageResponse;
import com.bidpatch.server.submission.document.dto.DownloadedDocument;
import com.bidpatch.server.submission.document.dto.UploadDocumentResponse;
import com.bidpatch.server.submission.document.service.DocumentService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/tracked-notices/{trackedNoticeId}/documents")
class DocumentController {

	private final DocumentService documentService;

	@PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	ResponseEntity<UploadDocumentResponse> uploadDocument(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@RequestPart("file") MultipartFile file,
			@RequestParam(required = false) Long replacesDocumentId
	) {
		UploadDocumentResponse response = documentService.uploadDocument(
				user.userId(), trackedNoticeId, idempotencyKey, replacesDocumentId, file);
		return ResponseEntity.status(HttpStatus.CREATED)
				.cacheControl(CacheControl.noStore())
				.body(response);
	}

	@GetMapping
	ResponseEntity<DocumentPageResponse> getDocuments(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Long cursor
	) {
		DocumentPageResponse response = documentService.getDocuments(user.userId(), trackedNoticeId, limit, cursor);
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(response);
	}

	@DeleteMapping("/{documentId}")
	ResponseEntity<Void> deleteDocument(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@PathVariable Long documentId
	) {
		documentService.deleteDocument(user.userId(), trackedNoticeId, documentId);
		return ResponseEntity.status(HttpStatus.NO_CONTENT)
				.cacheControl(CacheControl.noStore())
				.build();
	}

	@GetMapping("/{documentId}/download")
	ResponseEntity<Resource> downloadDocument(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@PathVariable Long documentId
	) {
		DownloadedDocument document = documentService.downloadDocument(user.userId(), trackedNoticeId, documentId);
		String disposition = ContentDisposition.attachment()
				.filename(document.fileName(), StandardCharsets.UTF_8)
				.build()
				.toString();
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.contentType(MediaType.APPLICATION_OCTET_STREAM)
				.contentLength(document.sizeBytes())
				.header(HttpHeaders.CONTENT_DISPOSITION, disposition)
				.header("X-Content-Type-Options", "nosniff")
				.body(document.resource());
	}
}
