package com.bidpatch.server.analysis.dto;

import java.util.List;

public record AnalysisRevisionChange(
		String category,
		String kind,
		String summary,
		List<AnalysisNoticeEvidence> beforeEvidence,
		List<AnalysisNoticeEvidence> afterEvidence,
		List<String> previousItemIds,
		List<Integer> newItemPositions
) {
}
