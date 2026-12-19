package com.bidpatch.server.notification.dto;

import com.bidpatch.server.mail.outbox.EmailOutbox;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationTargetTab;
import com.bidpatch.server.notification.domain.NotificationType;
import java.time.Instant;

public record NotificationResponse(
		String id,
		NotificationType type,
		String title,
		String body,
		String trackedNoticeId,
		String noticeVersionId,
		String changeId,
		String reviewId,
		NotificationTargetTab targetTab,
		boolean read,
		Instant readAt,
		Instant createdAt,
		EmailOutbox.Status emailStatus
) {

	public static NotificationResponse from(Notification notification, EmailOutbox.Status emailStatus) {
		return new NotificationResponse(
				String.valueOf(notification.getId()),
				notification.getType(),
				notification.getTitle(),
				notification.getBody(),
				notification.getTrackedNoticeId() == null ? null : String.valueOf(notification.getTrackedNoticeId()),
				notification.getNoticeVersionId() == null ? null : String.valueOf(notification.getNoticeVersionId()),
				notification.getChangeId() == null ? null : String.valueOf(notification.getChangeId()),
				notification.getReviewId() == null ? null : String.valueOf(notification.getReviewId()),
				notification.getTargetTab(),
				notification.isRead(),
				notification.getReadAt(),
				notification.getCreatedAt(),
				emailStatus
		);
	}
}
