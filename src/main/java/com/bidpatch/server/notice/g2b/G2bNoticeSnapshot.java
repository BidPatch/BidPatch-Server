package com.bidpatch.server.notice.g2b;

import com.bidpatch.server.notice.domain.Notice;
import java.time.Instant;

public record G2bNoticeSnapshot(
		String noticeNumber,
		Notice.ProcurementRoute route,
		String officialRevision,
		String title,
		String noticeKind,
		String noticeAgency,
		String demandAgency,
		Instant publishedAt,
		Instant bidDeadlineAt,
		String sourceUrl,
		String sourceMetadataJson,
		Notice.Status status
) {
	public boolean ended() {
		return status == Notice.Status.ENDED;
	}
}
