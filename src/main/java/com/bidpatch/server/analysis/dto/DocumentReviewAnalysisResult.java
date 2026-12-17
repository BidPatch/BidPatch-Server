package com.bidpatch.server.analysis.dto;

import java.util.List;

public record DocumentReviewAnalysisResult(
		String reviewId,
		List<AnalysisReviewItem> items
) {
}
