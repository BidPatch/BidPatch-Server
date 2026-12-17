package com.bidpatch.server.submission.review.controller;

import com.bidpatch.server.submission.review.dto.ReviewResultsResponse;
import com.bidpatch.server.submission.review.dto.StartReviewResponse;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService.StartReviewOutcome;
import com.bidpatch.server.submission.review.service.ReviewService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/tracked-notices/{trackedNoticeId}/review-results")
public class ReviewController {

	private final ReviewAnalysisService reviewAnalysisService;
	private final ReviewService reviewService;

	@PostMapping
	public ResponseEntity<StartReviewResponse> startReview(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId
	) {
		StartReviewOutcome outcome = reviewAnalysisService.enqueueReviewForLatest(user.userId(), trackedNoticeId);
		StartReviewResponse response = outcome.response();
		if (outcome.alreadyReady()) {
			return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
		}
		URI location = URI.create(
				"/api/v1/tracked-notices/" + trackedNoticeId + "/review-results?reviewId=" + response.reviewId());
		return ResponseEntity.accepted().location(location).cacheControl(CacheControl.noStore()).body(response);
	}

	@GetMapping
	public ResponseEntity<ReviewResultsResponse> getReviewResults(
			@User UserSummary user,
			@PathVariable Long trackedNoticeId,
			@RequestParam(required = false) Long noticeVersionId,
			@RequestParam(required = false) Long reviewId,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Long cursor
	) {
		ReviewResultsResponse response = reviewService.getReviewResults(
				user.userId(), trackedNoticeId, noticeVersionId, reviewId, limit, cursor);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}
}
