package com.bidpatch.server.analysis.dto;

import java.util.List;

public record InitialChecklistAnalysisResult(
		String noticeVersionId,
		List<AnalysisChecklistItem> checklistItems,
		List<AnalysisSubmissionUnit> submissionUnits
) {
}
