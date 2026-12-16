package com.bidpatch.server.analysis.dto;

public record AnalysisNoticeEvidence(
		String noticeVersionId,
		String attachmentId,
		String location,
		String excerpt
) {
}
