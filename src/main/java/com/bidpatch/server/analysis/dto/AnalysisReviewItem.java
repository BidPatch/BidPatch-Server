package com.bidpatch.server.analysis.dto;

import java.util.List;

public record AnalysisReviewItem(
		String checklistItemId,
		String status,
		String reason,
		String nextAction,
		List<AnalysisNoticeEvidence> noticeEvidence,
		List<AnalysisDocumentEvidence> documentEvidence
) {
}
