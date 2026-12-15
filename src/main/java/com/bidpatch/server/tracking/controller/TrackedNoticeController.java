package com.bidpatch.server.tracking.controller;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.tracking.dto.NoticeVersionPageResponse;
import com.bidpatch.server.tracking.dto.TrackedNoticePageResponse;
import com.bidpatch.server.tracking.dto.TrackedNoticeResponse;
import com.bidpatch.server.tracking.service.DownloadedAttachment;
import com.bidpatch.server.tracking.service.TrackedNoticeService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/tracked-notices")
class TrackedNoticeController {

	private final TrackedNoticeService trackedNoticeService;

	@GetMapping
	ResponseEntity<TrackedNoticePageResponse> getTrackedNotices(
			@User UserSummary user,
			@RequestParam(required = false) Notice.Status status,
			@RequestParam(required = false) Long cursor
	) {
		TrackedNoticePageResponse response = trackedNoticeService.getTrackedNotices(user.userId(), status, cursor);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}

	@GetMapping("/{trackedNoticeId}")
	ResponseEntity<TrackedNoticeResponse> getTrackedNotice(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId
	) {
		return trackedNoticeService.getTrackedNotice(user.userId(), trackedNoticeId)
				.map(response -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}

	@DeleteMapping("/{trackedNoticeId}")
	ResponseEntity<Void> untrackTrackedNotice(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId
	) {
		trackedNoticeService.untrackTrackedNotice(user.userId(), trackedNoticeId);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@GetMapping("/{trackedNoticeId}/versions")
	ResponseEntity<NoticeVersionPageResponse> getNoticeVersions(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@RequestParam(required = false) Integer cursor
	) {
		return trackedNoticeService.getNoticeVersions(user.userId(), trackedNoticeId, cursor)
				.map(response -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}

	@GetMapping("/{trackedNoticeId}/versions/{noticeVersionId}/attachments/{attachmentId}/download")
	ResponseEntity<Resource> downloadNoticeAttachment(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@PathVariable Long noticeVersionId,
			@PathVariable Long attachmentId
	) {
		return trackedNoticeService.downloadNoticeAttachment(
						user.userId(), trackedNoticeId, noticeVersionId, attachmentId)
				.map(TrackedNoticeController::attachmentResponse)
				.orElseGet(() -> ResponseEntity.notFound().build());
	}

	private static ResponseEntity<Resource> attachmentResponse(DownloadedAttachment attachment) {
		String disposition = ContentDisposition.attachment()
				.filename(attachment.fileName(), StandardCharsets.UTF_8)
				.build()
				.toString();
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.contentType(MediaType.APPLICATION_OCTET_STREAM)
				.header(HttpHeaders.CONTENT_DISPOSITION, disposition)
				.header("X-Content-Type-Options", "nosniff")
				.body(attachment.resource());
	}
}
