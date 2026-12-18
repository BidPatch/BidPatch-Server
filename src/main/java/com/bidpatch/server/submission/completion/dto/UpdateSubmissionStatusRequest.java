package com.bidpatch.server.submission.completion.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record UpdateSubmissionStatusRequest(
		@NotBlank @Pattern(regexp = POSITIVE_ID_PATTERN) String noticeVersionId,
		@NotNull Boolean markedSubmitted
) {

	public static final String POSITIVE_ID_PATTERN = "[1-9][0-9]{0,18}";
}
