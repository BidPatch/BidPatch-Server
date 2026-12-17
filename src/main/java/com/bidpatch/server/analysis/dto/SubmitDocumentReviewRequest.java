package com.bidpatch.server.analysis.dto;

public record SubmitDocumentReviewRequest(String type, String reviewId) {

	public static SubmitDocumentReviewRequest forReview(Long reviewId) {
		return new SubmitDocumentReviewRequest("DOCUMENT_REVIEW", reviewId.toString());
	}
}
