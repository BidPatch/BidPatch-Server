package com.bidpatch.server.tracking.dto;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import java.time.Instant;

public record TrackedNoticeResponse(
		String trackedNoticeId,
		String noticeNumber,
		Instant trackedAt,
		Notice.Status status,
		Notice.CollectionStatus collectionStatus,
		NoticeVersionResponse latestVersion,
		CollectionFailureResponse collectionFailure
) {
	public static TrackedNoticeResponse from(
			TrackedNotice trackedNotice,
			Notice notice,
			NoticeVersionResponse latestVersion
	) {
		return new TrackedNoticeResponse(
				trackedNotice.getId().toString(),
				notice.getNoticeNumber(),
				trackedNotice.getTrackedAt(),
				notice.getStatus(),
				notice.getCollectionStatus(),
				latestVersion,
				CollectionFailureResponse.from(notice.getCollectionFailure())
		);
	}
}
