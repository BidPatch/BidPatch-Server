package com.bidpatch.server.notification.dto;

import com.bidpatch.server.mail.outbox.EmailOutbox;
import java.time.Instant;
import java.util.List;

public record NotificationEmailResponse(
		EmailOutbox.Status status,
		String maskedRecipient,
		String subject,
		String textBody,
		String noticeVersionId,
		String officialRevision,
		String reviewId,
		Instant updatedAt,
		Instant cancelUntil,
		List<EmailOutbox.Action> allowedActions,
		long revision,
		boolean simulated,
		String reasonCode
) {
}
