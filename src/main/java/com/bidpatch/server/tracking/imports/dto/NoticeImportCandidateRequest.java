package com.bidpatch.server.tracking.imports.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Locale;

public record NoticeImportCandidateRequest(
		@NotNull @Pattern(regexp = NOTICE_NUMBER_PATTERN) String noticeNumber,
		@Pattern(regexp = OFFICIAL_REVISION_PATTERN) String officialRevision
) {
	public static final String NOTICE_NUMBER_PATTERN = "[A-Za-z0-9-]{1,64}";
	public static final String OFFICIAL_REVISION_PATTERN = "[0-9]{1,3}";

	public NoticeImportCandidateRequest normalized() {
		return new NoticeImportCandidateRequest(noticeNumber.toUpperCase(Locale.ROOT), officialRevision);
	}
}
