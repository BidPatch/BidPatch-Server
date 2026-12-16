package com.bidpatch.server.notice.checklist.controller;

import com.bidpatch.server.notice.checklist.dto.ChecklistResponse;
import com.bidpatch.server.notice.checklist.service.ChecklistService;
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
@RequestMapping("/api/v1/tracked-notices/{trackedNoticeId}/checklist")
public class ChecklistController {

	private final ChecklistService checklistService;

	@GetMapping
	public ResponseEntity<ChecklistResponse> getChecklist(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@RequestParam(required = false) Long noticeVersionId
	) {
		ChecklistResponse response = checklistService.getChecklist(user.userId(), trackedNoticeId, noticeVersionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}
}
