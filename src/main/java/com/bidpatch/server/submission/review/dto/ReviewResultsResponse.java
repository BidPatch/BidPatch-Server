package com.bidpatch.server.submission.review.dto;

import com.bidpatch.server.shared.domain.FailureDetails;
import java.util.List;

public record ReviewResultsResponse(
		String noticeVersionId,
		ReviewStatus status,
		ReviewResultResponse result,
		List<ReviewRunResponse> history,
		String nextCursor,
		FailureDetails failure
) {
}
