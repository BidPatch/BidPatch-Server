package com.bidpatch.server.analysis.dto;

import com.bidpatch.server.shared.domain.FailureDetails;
import tools.jackson.databind.JsonNode;

public record AnalysisStatusResponse(
		String analysisId,
		String type,
		String status,
		JsonNode result,
		FailureDetails failure
) {
}
