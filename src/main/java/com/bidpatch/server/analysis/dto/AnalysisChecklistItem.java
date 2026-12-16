package com.bidpatch.server.analysis.dto;

import java.time.Instant;
import java.util.List;

public record AnalysisChecklistItem(
		String title,
		String applicability,
		List<String> requiredDocuments,
		String criteria,
		Instant dueAt,
		String submissionMethod,
		List<AnalysisNoticeEvidence> evidence,
		Integer position,
		String previousItemId
) {
}
