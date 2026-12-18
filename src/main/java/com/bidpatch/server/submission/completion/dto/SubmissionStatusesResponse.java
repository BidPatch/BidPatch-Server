package com.bidpatch.server.submission.completion.dto;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import java.util.List;

public record SubmissionStatusesResponse(
		String noticeVersionId,
		String officialRevision,
		Checklist.Status checklistStatus,
		List<SubmissionStatusItemResponse> items
) {
}
