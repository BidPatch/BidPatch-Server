package com.bidpatch.server.analysis.dto;

import java.util.List;

public record RevisionAnalysisResult(
		String fromVersionId,
		String toVersionId,
		List<AnalysisRevisionChange> changes,
		List<AnalysisChecklistItem> checklistItems,
		List<AnalysisSubmissionUnit> submissionUnits
) {
}
