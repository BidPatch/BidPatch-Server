package com.bidpatch.server.notice.change.domain;

import java.util.List;

public record ChecklistItemIds(List<Long> before, List<Long> after) {
}
