package com.bidpatch.server.submission.review.dto;

import com.bidpatch.server.submission.review.domain.Review;
import java.time.Instant;

public record ReviewRunResponse(
		String reviewId,
		Review.Status status,
		Instant createdAt
) {

	public static ReviewRunResponse from(Review review) {
		return new ReviewRunResponse(
				review.getId().toString(),
				review.getStatus(),
				review.getCreatedAt()
		);
	}
}
