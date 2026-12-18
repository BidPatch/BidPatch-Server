package com.bidpatch.server.notification.dto;

public record UnreadCountResponse(
		long unreadCount,
		String latestNotificationId
) {
}
