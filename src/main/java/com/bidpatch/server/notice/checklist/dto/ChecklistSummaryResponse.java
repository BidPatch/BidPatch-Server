package com.bidpatch.server.notice.checklist.dto;

import java.util.List;

public record ChecklistSummaryResponse(
		String id,
		String noticeVersionId,
		List<ChecklistItemResponse> items
) {
}
