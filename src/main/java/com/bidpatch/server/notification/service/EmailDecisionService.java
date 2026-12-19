package com.bidpatch.server.notification.service;

import com.bidpatch.server.mail.outbox.EmailOutbox;
import com.bidpatch.server.mail.outbox.EmailOutboxRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.dto.DecideEmailRequest;
import com.bidpatch.server.notification.dto.NotificationEmailResponse;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class EmailDecisionService {

	private final EmailOutboxRepository emailOutboxRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final NotificationDeliveryPolicy notificationDeliveryPolicy;
	private final Clock clock = Clock.systemUTC();

	@Transactional(readOnly = true)
	public NotificationEmailResponse getEmail(Long userId, Long notificationId) {
		EmailOutbox draft = emailOutboxRepository.findByUserIdAndNotificationIdAndTemplateCode(
				userId, notificationId, NotificationType.AUTO_REVIEW_ACTION_REQUIRED.name())
				.orElseThrow(EmailDecisionService::notFound);
		requireOwnedNotification(userId, draft);
		return toResponse(draft, clock.instant());
	}

	@Transactional
	public NotificationEmailResponse decideEmail(Long userId, Long notificationId, DecideEmailRequest request) {
		EmailOutbox draft = emailOutboxRepository.findDraftForUpdate(userId, notificationId)
				.orElseThrow(EmailDecisionService::notFound);
		requireOwnedNotification(userId, draft);
		Instant now = clock.instant();
		if (draft.repeatsDecision(request.action(), request.revision())) {
			return toResponse(draft, now);
		}
		if (draft.getRevision() != request.revision()) {
			throw new ApplicationException(ErrorCode.EMAIL_DECISION_CONFLICT);
		}
		// 이미 승인된 메일의 취소는 외부 조회를 기다리지 않고 점유와 같은 잠금에서 결정한다.
		if (draft.getStatus() == EmailOutbox.Status.WAITING_APPROVAL
				&& request.action() != EmailOutbox.Action.CANCEL) {
			String reason = notificationDeliveryPolicy.skipReason(draft, now);
			now = clock.instant();
			if (draft.getExpiresAt() == null || !draft.getExpiresAt().isAfter(now)) {
				reason = "EXPIRED";
			}
			if (reason != null) {
				draft.markSkipped(now, reason);
				emailOutboxRepository.flush();
				return toResponse(draft, now);
			}
		}
		if (!draft.decide(request.action(), request.revision(), now)) {
			throw new ApplicationException(ErrorCode.EMAIL_DECISION_CONFLICT);
		}
		emailOutboxRepository.flush();
		return toResponse(draft, now);
	}

	private void requireOwnedNotification(Long userId, EmailOutbox draft) {
		Notification notification = draft.getNotification();
		if (draft.getSimulated() == null || !draft.requiresApproval() || !userId.equals(draft.getUserId())
				|| notification == null || notification.getType() != NotificationType.AUTO_REVIEW_ACTION_REQUIRED
				|| !userId.equals(notification.getUserId())
				|| !Objects.equals(draft.getTrackedNoticeId(), notification.getTrackedNoticeId())
				|| notification.getReviewId() == null || notification.getNoticeVersionId() == null) {
			throw notFound();
		}
	}

	private NotificationEmailResponse toResponse(EmailOutbox draft, Instant now) {
		Notification notification = draft.getNotification();
		Long versionId = notification.getNoticeVersionId();
		String officialRevision = noticeVersionRepository.findById(versionId)
				.map(NoticeVersion::getOfficialRevision).orElse(null);
		String recipient = draft.getRecipientEmail();
		int at = recipient.indexOf('@');
		String masked = at <= 0 ? "***" : recipient.charAt(0) + "***" + recipient.substring(at);
		String reason = draft.getStatus() == EmailOutbox.Status.SKIPPED ? draft.getLastError() : null;
		return new NotificationEmailResponse(draft.getStatus(), masked, draft.getSubject(), draft.getTextBody(),
				versionId.toString(), officialRevision, notification.getReviewId().toString(),
				draft.getUpdatedAt(), draft.cancelUntil(), draft.allowedActions(now), draft.getRevision(),
				Boolean.TRUE.equals(draft.getSimulated()), reason);
	}

	private static ApplicationException notFound() {
		return new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND, "보완 메일을 찾을 수 없습니다.");
	}
}
