package com.bidpatch.server.tracking.imports.dto;

import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;

public record NoticeImportItemResponse(
		String noticeNumber,
		String officialRevision,
		String observedRevision,
		String confirmedRevision,
		String collectedRevision,
		String outcome,
		String trackedNoticeId,
		String reasonCode
) {
	public static NoticeImportItemResponse from(NoticeImportItem item) {
		return new NoticeImportItemResponse(
				item.getNoticeNumber(),
				item.getCollectedRevision(),
				item.getObservedRevision(),
				item.getConfirmedRevision(),
				item.getCollectedRevision(),
				item.getOutcome().name(),
				item.getTrackedNoticeId() == null ? null : item.getTrackedNoticeId().toString(),
				item.getReasonCode()
		);
	}
}
