package com.bidpatch.server.notice.checklist.dto;

import com.bidpatch.server.notice.version.domain.NoticeEvidence;

public record ChecklistEvidenceResponse(
		String noticeVersionId,
		String attachmentId,
		String location,
		String excerpt
) {

	public static ChecklistEvidenceResponse from(NoticeEvidence evidence) {
		return new ChecklistEvidenceResponse(
				evidence.noticeVersionId().toString(),
				evidence.attachmentId() == null ? null : evidence.attachmentId().toString(),
				evidence.location(),
				evidence.excerpt()
		);
	}
}
