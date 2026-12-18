package com.bidpatch.server.notification.dto;

import java.time.Instant;

public record MarkAllReadResponse(
		int updatedCount,
		Instant readAt
) {
}
