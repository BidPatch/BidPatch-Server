package com.bidpatch.server.submission.completion.controller;

import com.bidpatch.server.submission.completion.dto.SubmissionStatusesResponse;
import com.bidpatch.server.submission.completion.dto.UpdateSubmissionStatusRequest;
import com.bidpatch.server.submission.completion.dto.UpdateSubmissionStatusResponse;
import com.bidpatch.server.submission.completion.service.SubmissionStatusService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/tracked-notices/{trackedNoticeId}/submission-statuses")
public class SubmissionStatusController {

	private final SubmissionStatusService submissionStatusService;

	@GetMapping
	public ResponseEntity<SubmissionStatusesResponse> getSubmissionStatuses(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@RequestParam(required = false) Long noticeVersionId
	) {
		SubmissionStatusesResponse response = submissionStatusService.getSubmissionStatuses(
				user.userId(), trackedNoticeId, noticeVersionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}

	@PutMapping("/{unitCode}")
	public ResponseEntity<UpdateSubmissionStatusResponse> updateSubmissionStatus(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@PathVariable String unitCode,
			@RequestParam(defaultValue = "false") boolean requireLatest,
			@Valid @RequestBody UpdateSubmissionStatusRequest request
	) {
		UpdateSubmissionStatusResponse response = submissionStatusService.updateSubmissionStatus(
				user.userId(),
				trackedNoticeId,
				unitCode,
				request.noticeVersionId(),
				request.markedSubmitted(),
				requireLatest
		);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}
}
