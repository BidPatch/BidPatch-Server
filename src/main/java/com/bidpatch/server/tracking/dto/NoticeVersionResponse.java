package com.bidpatch.server.tracking.dto;

import com.bidpatch.server.notice.version.domain.NoticeVersion;
import java.time.Instant;
import java.util.List;

public record NoticeVersionResponse(
		String id,
		int versionNumber,
		String officialRevision,
		String title,
		Instant bidDeadlineAt,
		String noticeKind,
		String noticeAgency,
		String demandAgency,
		Instant publishedAt,
		Instant collectedAt,
		String sourceUrl,
		List<NoticeAttachmentResponse> attachments
) {
	public static NoticeVersionResponse from(NoticeVersion version, List<NoticeAttachmentResponse> attachments) {
		return new NoticeVersionResponse(
				version.getId().toString(),
				version.getVersionNumber(),
				version.getOfficialRevision(),
				version.getTitle(),
				version.getBidDeadlineAt(),
				version.getNoticeKind(),
				version.getNoticeAgency(),
				version.getDemandAgency(),
				version.getPublishedAt(),
				version.getCollectedAt(),
				version.getSourceUrl(),
				attachments
		);
	}
}
