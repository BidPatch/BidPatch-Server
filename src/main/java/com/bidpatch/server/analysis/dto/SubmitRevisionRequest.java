package com.bidpatch.server.analysis.dto;

public record SubmitRevisionRequest(String type, String fromVersionId, String toVersionId) {

	public static SubmitRevisionRequest forVersions(Long fromVersionId, Long toVersionId) {
		return new SubmitRevisionRequest("REVISION", fromVersionId.toString(), toVersionId.toString());
	}
}
