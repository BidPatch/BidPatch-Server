package com.bidpatch.server.submission.review.dto;

import com.bidpatch.server.submission.review.domain.ReviewItem;
import java.util.List;

public record ReviewItemResponse(
		String checklistItemId,
		ReviewItem.Status status,
		String reason,
		String nextAction,
		List<ReviewNoticeEvidenceResponse> noticeEvidence,
		List<ReviewDocumentEvidenceResponse> documentEvidence
) {

	public static ReviewItemResponse from(ReviewItem item) {
		List<ReviewNoticeEvidenceResponse> noticeEvidence = item.getNoticeEvidence().stream()
				.map(ReviewNoticeEvidenceResponse::from)
				.toList();
		List<ReviewDocumentEvidenceResponse> documentEvidence = item.getDocumentEvidence().stream()
				.map(ReviewDocumentEvidenceResponse::from)
				.toList();
		return new ReviewItemResponse(
				item.getChecklistItemId().toString(),
				item.getStatus(),
				item.getReason(),
				item.getNextAction(),
				noticeEvidence,
				documentEvidence
		);
	}
}
