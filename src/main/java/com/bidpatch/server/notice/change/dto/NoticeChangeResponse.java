package com.bidpatch.server.notice.change.dto;

import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.shared.domain.FailureDetails;
import java.time.Instant;
import java.util.List;

public record NoticeChangeResponse(
		String changeId,
		String fromVersionId,
		String toVersionId,
		Instant detectedAt,
		NoticeChange.ComparisonStatus comparisonStatus,
		List<ChangeItemResponse> changes,
		FailureDetails failure
) {

	public static NoticeChangeResponse from(NoticeChange change) {
		List<ChangeItemResponse> changeItems = null;
		if (change.getComparisonStatus() == NoticeChange.ComparisonStatus.READY) {
			changeItems = change.getChanges() == null
					? List.of()
					: change.getChanges().stream().map(ChangeItemResponse::from).toList();
		}
		FailureDetails failure = change.getComparisonStatus() == NoticeChange.ComparisonStatus.FAILED
				? change.getFailure()
				: null;
		return new NoticeChangeResponse(
				change.getId().toString(),
				change.getFromVersion().getId().toString(),
				change.getToVersion().getId().toString(),
				change.getDetectedAt(),
				change.getComparisonStatus(),
				changeItems,
				failure
		);
	}
}
