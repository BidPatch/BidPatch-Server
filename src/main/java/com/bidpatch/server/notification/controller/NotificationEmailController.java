package com.bidpatch.server.notification.controller;

import com.bidpatch.server.notification.dto.DecideEmailRequest;
import com.bidpatch.server.notification.dto.NotificationEmailResponse;
import com.bidpatch.server.notification.service.EmailDecisionService;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/notifications/{notificationId}/email")
public class NotificationEmailController {

	private final EmailDecisionService emailDecisionService;

	@GetMapping
	public ResponseEntity<NotificationEmailResponse> getEmail(
			@User UserSummary user,
			@PathVariable Long notificationId
	) {
		NotificationEmailResponse response = emailDecisionService.getEmail(user.userId(), notificationId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}

	@PatchMapping
	public ResponseEntity<NotificationEmailResponse> decideEmail(
			@User UserSummary user,
			@PathVariable Long notificationId,
			@Valid @RequestBody DecideEmailRequest request
	) {
		NotificationEmailResponse response = emailDecisionService.decideEmail(user.userId(), notificationId, request);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
	}
}
