package com.bidpatch.server.tracking.imports.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Locale;

public record NoticeImportCandidateRequest(
		@NotNull @Pattern(regexp = "[A-Za-z0-9-]{1,64}") String noticeNumber,
		@Pattern(regexp = "[0-9]{1,3}") String officialRevision
) {
	public NoticeImportCandidateRequest normalized() {
		return new NoticeImportCandidateRequest(noticeNumber.toUpperCase(Locale.ROOT), officialRevision);
	}
}
