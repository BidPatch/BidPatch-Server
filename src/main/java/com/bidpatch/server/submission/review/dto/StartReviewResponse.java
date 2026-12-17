package com.bidpatch.server.submission.review.dto;

import com.bidpatch.server.submission.review.domain.Review;

public record StartReviewResponse(
		String reviewId,
		String noticeVersionId,
		String checklistId,
		Review.Status status
) {

	public static StartReviewResponse from(Review review, Long noticeVersionId) {
		return new StartReviewResponse(
				review.getId().toString(),
				noticeVersionId.toString(),
				review.getChecklistId().toString(),
				review.getStatus()
		);
	}
}
