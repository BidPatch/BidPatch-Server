package com.bidpatch.server.notification.service;

import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.RenderedEmail;
import com.bidpatch.server.mail.outbox.EmailOutbox;
import com.bidpatch.server.mail.outbox.EmailOutboxRequest;
import com.bidpatch.server.mail.outbox.EmailOutboxService;
import com.bidpatch.server.notification.deadline.DeadlineReminderService;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Instant;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 매 발송 시점에 수신자와 근거를 확인한다. 조회 실패는 생략 사유로 변환하지 않는다. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class NotificationDeliveryPolicy {

	private final UserRepository userRepository;
	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NotificationRepository notificationRepository;
	private final DeadlineReminderService deadlineReminderService;
	private final AutoReviewEmailService autoReviewEmailService;
	private final EmailSender emailSender;

	public Delivery prepare(EmailOutbox outbox, Instant now) {
		NotificationType type = outbox.notificationType();
		if (type == null) {
			return Delivery.skip("UNKNOWN_TEMPLATE");
		}
		if (outbox.getExpiresAt() != null && !outbox.getExpiresAt().isAfter(now)) {
			return Delivery.skip("EXPIRED");
		}
		if (outbox.isAutoReviewMail() && !outbox.getCreatedAt().plus(EmailOutbox.AUTO_REVIEW_TTL).isAfter(now)) {
			return Delivery.skip("EXPIRED");
		}
		if (outbox.getSimulated() == null ? outbox.isAutoReviewMail()
				: outbox.getSimulated() == emailSender.isLive()) {
			return Delivery.skip("DELIVERY_MODE_CHANGED");
		}
		User user = userRepository.findById(outbox.getUserId()).orElse(null);
		if (user == null) {
			return Delivery.skip("USER_NOT_FOUND");
		}
		if (!EmailOutboxService.canReceive(user)) {
			return Delivery.skip("NOTIFICATIONS_DISABLED");
		}
		if (!outbox.getRecipientEmail().equals(user.getEmail())) {
			return Delivery.skip("RECIPIENT_CHANGED");
		}
		TrackedNotice tracked = null;
		if (outbox.getTrackedNoticeId() != null) {
			tracked = trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(
					outbox.getTrackedNoticeId(), outbox.getUserId()).orElse(null);
			if (tracked == null || tracked.getTrackedAt().isAfter(outbox.getCreatedAt())) {
				return Delivery.skip("UNTRACKED");
			}
		}
		RenderedEmail stored = new RenderedEmail(outbox.getSubject(), outbox.getTextBody(), outbox.getHtmlBody());
		if (type == NotificationType.REVISION_READY) {
			return Delivery.send(user.getEmail(), stored);
		}
		if (tracked == null || outbox.getNotificationId() == null) {
			return Delivery.skip("NO_NOTIFICATION");
		}
		Notification notification = notificationRepository.findById(outbox.getNotificationId()).orElse(null);
		if (notification == null || notification.getType() != type
				|| !tracked.getId().equals(notification.getTrackedNoticeId())
				|| !outbox.getUserId().equals(notification.getUserId())
				|| !outbox.getDedupKey().equals("email:" + notification.getDedupKey())) {
			return Delivery.skip("NOTIFICATION_CHANGED");
		}
		if (type == NotificationType.DEADLINE_APPROACHING) {
			return deadlineReminderService.refreshEmail(tracked, notification, now)
					.map(mail -> Delivery.send(user.getEmail(), mail))
					.orElseGet(() -> Delivery.skip("DEADLINE_NO_LONGER_APPLICABLE"));
		}
		EmailOutboxRequest current = autoReviewEmailService.current(notification, now).orElse(null);
		if (current == null) {
			return Delivery.skip("REVIEW_NO_LONGER_APPLICABLE");
		}
		if (!stored.subject().equals(current.subject()) || !stored.textBody().equals(current.textBody())
				|| !Objects.equals(stored.htmlBody(), current.htmlBody())) {
			return Delivery.skip("DRAFT_CHANGED");
		}
		return Delivery.send(user.getEmail(), stored);
	}

	public record Delivery(String skipReason, EmailMessage message) {
		private static Delivery skip(String reason) {
			return new Delivery(reason, null);
		}

		private static Delivery send(String recipient, RenderedEmail mail) {
			return new Delivery(null, new EmailMessage(recipient, mail.subject(), mail.textBody(), mail.htmlBody()));
		}
	}
}
