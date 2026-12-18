package com.bidpatch.server.submission.completion.dto;

public record UpdateSubmissionStatusResponse(
		String noticeVersionId,
		String officialRevision,
		SubmissionStatusItemResponse item
) {
}
