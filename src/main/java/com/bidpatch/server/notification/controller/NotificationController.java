package com.bidpatch.server.notification.controller;

import com.bidpatch.server.notification.dto.MarkAllReadResponse;
import com.bidpatch.server.notification.dto.NotificationPageResponse;
import com.bidpatch.server.notification.dto.NotificationResponse;
import com.bidpatch.server.notification.dto.UnreadCountResponse;
import com.bidpatch.server.notification.service.NotificationService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/notifications")
public class NotificationController {

	private final NotificationService notificationService;

	@GetMapping
	public ResponseEntity<NotificationPageResponse> getNotifications(
			@User UserSummary user,
			@RequestParam(required = false) Boolean unreadOnly,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Long cursor
	) {
		NotificationPageResponse response = notificationService.getNotifications(
				user.userId(), unreadOnly, limit, cursor);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}

	@GetMapping("/unread-count")
	public ResponseEntity<UnreadCountResponse> getUnreadCount(@User UserSummary user) {
		UnreadCountResponse response = notificationService.getUnreadCount(user.userId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}

	@PatchMapping("/{notificationId}/read")
	public ResponseEntity<NotificationResponse> markRead(
			@User UserSummary user,
			@PathVariable Long notificationId
	) {
		NotificationResponse response = notificationService.markRead(user.userId(), notificationId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}

	@PostMapping("/read-all")
	public ResponseEntity<MarkAllReadResponse> markAllRead(@User UserSummary user) {
		MarkAllReadResponse response = notificationService.markAllRead(user.userId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}
}
