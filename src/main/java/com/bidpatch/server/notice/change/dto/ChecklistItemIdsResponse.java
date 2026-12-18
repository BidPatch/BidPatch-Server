package com.bidpatch.server.notice.change.dto;

import com.bidpatch.server.notice.change.domain.ChecklistItemIds;
import java.util.List;

public record ChecklistItemIdsResponse(List<String> before, List<String> after) {

	public static ChecklistItemIdsResponse from(ChecklistItemIds ids) {
		if (ids == null) {
			return new ChecklistItemIdsResponse(List.of(), List.of());
		}
		List<String> before = ids.before() == null
				? List.of()
				: ids.before().stream().map(Object::toString).toList();
		List<String> after = ids.after() == null
				? List.of()
				: ids.after().stream().map(Object::toString).toList();
		return new ChecklistItemIdsResponse(before, after);
	}
}
