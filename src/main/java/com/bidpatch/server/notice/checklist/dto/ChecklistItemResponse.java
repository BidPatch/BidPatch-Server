package com.bidpatch.server.notice.checklist.dto;

import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import java.time.Instant;
import java.util.List;

public record ChecklistItemResponse(
		String id,
		String previousItemId,
		String title,
		String applicability,
		List<String> requiredDocuments,
		String criteria,
		Instant dueAt,
		String submissionMethod,
		List<ChecklistEvidenceResponse> evidence
) {

	public static ChecklistItemResponse from(ChecklistItem item) {
		String previousId = item.getPreviousItem() == null ? null : item.getPreviousItem().getId().toString();
		List<ChecklistEvidenceResponse> evidenceList = item.getEvidence().stream()
				.map(ChecklistEvidenceResponse::from)
				.toList();
		return new ChecklistItemResponse(
				item.getId().toString(),
				previousId,
				item.getTitle(),
				item.getApplicability(),
				item.getRequiredDocuments(),
				item.getCriteria(),
				item.getDueAt(),
				item.getSubmissionMethod(),
				evidenceList
		);
	}
}
