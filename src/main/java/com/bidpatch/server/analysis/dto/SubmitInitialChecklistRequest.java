package com.bidpatch.server.analysis.dto;

public record SubmitInitialChecklistRequest(String type, String noticeVersionId) {

	public static SubmitInitialChecklistRequest forVersion(Long noticeVersionId) {
		return new SubmitInitialChecklistRequest("INITIAL_CHECKLIST", noticeVersionId.toString());
	}
}
