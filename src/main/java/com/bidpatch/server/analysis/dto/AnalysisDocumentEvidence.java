package com.bidpatch.server.analysis.dto;

public record AnalysisDocumentEvidence(
		String documentId,
		String location,
		String excerpt
) {
}
