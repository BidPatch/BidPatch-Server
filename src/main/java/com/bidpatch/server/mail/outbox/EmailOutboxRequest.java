package com.bidpatch.server.mail.outbox;

import com.bidpatch.server.mail.RenderedEmail;
import java.time.Instant;

/**
 * 대기열에 넣을 메일. 받는 사람 주소는 넣을 때 {@code userId}의 이메일로 정한다.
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
			RenderedEmail message,
			Instant expiresAt
	) {
		return new EmailOutboxRequest(userId, trackedNoticeId, notificationId, templateCode, dedupKey,
				message.subject(), message.textBody(), message.htmlBody(), expiresAt);
	}
}
