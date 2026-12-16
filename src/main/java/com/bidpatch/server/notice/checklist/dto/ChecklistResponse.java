package com.bidpatch.server.notice.checklist.dto;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.shared.domain.FailureDetails;

public record ChecklistResponse(
		String noticeVersionId,
		Checklist.Status status,
		ChecklistSummaryResponse checklist,
		FailureDetails failure
) {
}
