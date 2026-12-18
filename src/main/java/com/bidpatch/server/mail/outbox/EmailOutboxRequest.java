package com.bidpatch.server.mail.outbox;

import com.bidpatch.server.mail.EmailMessage;
import java.time.Instant;

/**
 * 대기열에 넣을 메일. {@code message.to()}는 비워 두고 받는 사람은 {@code userId}로 정한다.
 */
public record EmailOutboxRequest(
		Long userId,
		Long trackedNoticeId,
		Long notificationId,
		String templateCode,
		String dedupKey,
		String subject,
		String textBody,
		String htmlBody,
		Instant expiresAt
) {
	public static EmailOutboxRequest of(
			Long userId,
			Long trackedNoticeId,
			Long notificationId,
			String templateCode,
			String dedupKey,
			EmailMessage message,
			Instant expiresAt
	) {
		return new EmailOutboxRequest(userId, trackedNoticeId, notificationId, templateCode, dedupKey,
				message.subject(), message.textBody(), message.htmlBody(), expiresAt);
	}
}
