package com.bidpatch.server.notice.change.domain;

import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import java.util.List;

public record ChangeItem(
		Category category,
		Kind kind,
		String summary,
		ChecklistItemIds checklistItemIds,
		List<NoticeEvidence> beforeEvidence,
		List<NoticeEvidence> afterEvidence
) {

	public enum Category {
		DOCUMENT, REQUIREMENT, ELIGIBILITY, DEADLINE, RESUBMISSION, GENERAL
	}

	public enum Kind {
		ADDED, UPDATED, REMOVED
	}
}
