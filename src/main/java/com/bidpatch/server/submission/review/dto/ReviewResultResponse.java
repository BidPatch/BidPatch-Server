package com.bidpatch.server.submission.review.dto;

import java.time.Instant;
import java.util.List;

public record ReviewResultResponse(
		String id,
		String noticeVersionId,
		String checklistId,
		List<String> documentIds,
		Instant completedAt,
		List<ReviewItemResponse> items
) {
}
