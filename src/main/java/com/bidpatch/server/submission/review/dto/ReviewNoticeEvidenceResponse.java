package com.bidpatch.server.submission.review.dto;

import com.bidpatch.server.notice.version.domain.NoticeEvidence;

public record ReviewNoticeEvidenceResponse(
		String noticeVersionId,
		String attachmentId,
		String location,
		String excerpt
) {

	public static ReviewNoticeEvidenceResponse from(NoticeEvidence evidence) {
		return new ReviewNoticeEvidenceResponse(
				evidence.noticeVersionId().toString(),
				evidence.attachmentId() == null ? null : evidence.attachmentId().toString(),
				evidence.location(),
				evidence.excerpt()
		);
	}
}
