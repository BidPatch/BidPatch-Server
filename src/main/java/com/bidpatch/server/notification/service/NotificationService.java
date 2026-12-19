package com.bidpatch.server.notification.service;

import com.bidpatch.server.mail.outbox.EmailOutbox;
import com.bidpatch.server.mail.outbox.EmailOutboxRepository;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.dto.MarkAllReadResponse;
import com.bidpatch.server.notification.dto.NotificationPageResponse;
import com.bidpatch.server.notification.dto.NotificationResponse;
import com.bidpatch.server.notification.dto.UnreadCountResponse;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

	private static final int DEFAULT_LIMIT = 20;
	private static final int MAX_LIMIT = 100;

	private final NotificationRepository notificationRepository;
	private final EmailOutboxRepository emailOutboxRepository;
	private final Clock clock;

	@Autowired
	public NotificationService(NotificationRepository notificationRepository, EmailOutboxRepository emailOutboxRepository) {
		this(notificationRepository, emailOutboxRepository, Clock.systemUTC());
	}

	NotificationService(NotificationRepository notificationRepository, EmailOutboxRepository emailOutboxRepository,
			Clock clock) {
		this.emailOutboxRepository = emailOutboxRepository;
		this.notificationRepository = notificationRepository;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public NotificationPageResponse getNotifications(
			Long userId,
			Boolean unreadOnly,
			Integer limit,
			Long cursor
	) {
		int pageSize = limit == null ? DEFAULT_LIMIT : limit;
		if (pageSize < 1 || pageSize > MAX_LIMIT) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "limit은 1 이상 100 이하여야 합니다.");
		}
		if (cursor != null && cursor <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "cursor 값이 올바르지 않습니다.");
		}

		boolean onlyUnread = Boolean.TRUE.equals(unreadOnly);
		List<Notification> fetched = notificationRepository.findPageByUserId(
				userId, onlyUnread, cursor, PageRequest.of(0, pageSize + 1));

		boolean hasMore = fetched.size() > pageSize;
		int count = hasMore ? pageSize : fetched.size();
		Map<Long, EmailOutbox.Status> statuses = emailStatuses(userId, fetched.subList(0, count));
		List<NotificationResponse> items = new ArrayList<>(count);
		for (int index = 0; index < count; index++) {
			Notification item = fetched.get(index);
			items.add(NotificationResponse.from(item, statuses.get(item.getId())));
		}
		String nextCursor = hasMore ? String.valueOf(fetched.get(pageSize - 1).getId()) : null;
		long unreadCount = notificationRepository.countByUserIdAndReadAtIsNull(userId);
		return new NotificationPageResponse(items, unreadCount, nextCursor);
	}

	@Transactional(readOnly = true)
	public UnreadCountResponse getUnreadCount(Long userId) {
		long unreadCount = notificationRepository.countByUserIdAndReadAtIsNull(userId);
		String latestId = notificationRepository.findLatestIdByUserId(userId)
				.map(String::valueOf)
				.orElse(null);
		return new UnreadCountResponse(unreadCount, latestId);
	}

	@Transactional
	public NotificationResponse markRead(Long userId, Long notificationId) {
		if (notificationId == null || notificationId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "notificationId 값이 올바르지 않습니다.");
		}
		Notification notification = notificationRepository.findByIdAndUserId(notificationId, userId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND, "알림을 찾을 수 없습니다."));
		notification.markRead(clock.instant());
		return NotificationResponse.from(notification, emailStatuses(userId, List.of(notification)).get(notificationId));
	}

	private Map<Long, EmailOutbox.Status> emailStatuses(Long userId, List<Notification> notifications) {
		NotificationType type = NotificationType.AUTO_REVIEW_ACTION_REQUIRED;
		List<Long> ids = notifications.stream().filter(item -> item.getType() == type)
				.map(Notification::getId).toList();
		if (ids.isEmpty()) {
			return Map.of();
		}
		Map<Long, EmailOutbox.Status> statuses = new HashMap<>();
		List<EmailOutboxRepository.EmailStatus> matches = emailOutboxRepository
				.findByUserIdAndTemplateCodeAndSimulatedIsNotNullAndNotificationIdIn(userId, type.name(), ids);
		for (EmailOutboxRepository.EmailStatus item : matches) {
			statuses.put(item.getNotificationId(), item.getStatus());
		}
		return statuses;
	}

	@Transactional
	public MarkAllReadResponse markAllRead(Long userId) {
		Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
		int updatedCount = notificationRepository.markAllReadByUserId(userId, now);
		return new MarkAllReadResponse(updatedCount, now);
	}
}
