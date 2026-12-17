package com.bidpatch.server.submission.review.dto;

import com.bidpatch.server.submission.review.domain.Review;

public enum ReviewStatus {
	NO_UPLOADS,
	WAITING_FOR_CHECKLIST,
	NOT_REQUESTED,
	QUEUED,
	RUNNING,
	READY,
	FAILED;

	public static ReviewStatus from(Review.Status status) {
		return switch (status) {
			case QUEUED -> QUEUED;
			case RUNNING -> RUNNING;
			case READY -> READY;
			case FAILED -> FAILED;
		};
	}
}
