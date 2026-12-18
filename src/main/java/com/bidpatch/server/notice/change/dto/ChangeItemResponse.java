package com.bidpatch.server.notice.change.dto;

import com.bidpatch.server.notice.change.domain.ChangeItem;
import java.util.List;

public record ChangeItemResponse(
		ChangeItem.Category category,
		ChangeItem.Kind kind,
		String summary,
		ChecklistItemIdsResponse checklistItemIds,
		List<ChangeEvidenceResponse> beforeEvidence,
		List<ChangeEvidenceResponse> afterEvidence
) {

	public static ChangeItemResponse from(ChangeItem item) {
		List<ChangeEvidenceResponse> before = item.beforeEvidence() == null
				? List.of()
				: item.beforeEvidence().stream().map(ChangeEvidenceResponse::from).toList();
		List<ChangeEvidenceResponse> after = item.afterEvidence() == null
				? List.of()
				: item.afterEvidence().stream().map(ChangeEvidenceResponse::from).toList();
		return new ChangeItemResponse(
				item.category(),
				item.kind(),
				item.summary(),
				ChecklistItemIdsResponse.from(item.checklistItemIds()),
				before,
				after
		);
	}
}
