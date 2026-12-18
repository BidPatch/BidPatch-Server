package com.bidpatch.server.notification.dto;

import java.util.List;

public record NotificationPageResponse(
		List<NotificationResponse> items,
		long unreadCount,
		String nextCursor
) {
}
