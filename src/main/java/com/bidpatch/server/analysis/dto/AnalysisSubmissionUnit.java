package com.bidpatch.server.analysis.dto;

import java.util.List;

public record AnalysisSubmissionUnit(
		String unitCode,
		String label,
		String applicability,
		List<AnalysisNoticeEvidence> evidence
) {
}
