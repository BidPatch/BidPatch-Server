package com.bidpatch.server.notice.change.dto;

import com.bidpatch.server.notice.version.domain.NoticeEvidence;

public record ChangeEvidenceResponse(
		String noticeVersionId,
		String attachmentId,
		String location,
		String excerpt
) {

	public static ChangeEvidenceResponse from(NoticeEvidence evidence) {
		return new ChangeEvidenceResponse(
				evidence.noticeVersionId().toString(),
				evidence.attachmentId() == null ? null : evidence.attachmentId().toString(),
				evidence.location(),
				evidence.excerpt()
		);
	}
}
