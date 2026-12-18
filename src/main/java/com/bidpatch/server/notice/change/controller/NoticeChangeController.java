package com.bidpatch.server.notice.change.controller;

import com.bidpatch.server.notice.change.dto.NoticeChangePageResponse;
import com.bidpatch.server.notice.change.service.NoticeChangeService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/tracked-notices/{trackedNoticeId}/changes")
public class NoticeChangeController {

	private final NoticeChangeService noticeChangeService;

	@GetMapping
	public ResponseEntity<NoticeChangePageResponse> getChanges(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@RequestParam(required = false) Long toVersionId,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Long cursor
	) {
		NoticeChangePageResponse response = noticeChangeService.getChanges(
				user.userId(), trackedNoticeId, toVersionId, limit, cursor);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}
}
