package com.bidpatch.server.notification.service;

import com.bidpatch.server.mail.NotificationEmailTemplates;
import com.bidpatch.server.mail.RenderedEmail;
import com.bidpatch.server.mail.WebLinks;
import com.bidpatch.server.mail.outbox.EmailOutbox;
import com.bidpatch.server.mail.outbox.EmailOutboxRequest;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.dto.ReviewStatus;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.service.CurrentReviewLookup;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 대기열 등록과 발송 때 동일한 검토와 본문인지 검사한다. 과거 알림 자체는 그대로 보존한다. */
@Service
@RequiredArgsConstructor
public class AutoReviewEmailService {

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final ChecklistRepository checklistRepository;
	private final CurrentReviewLookup currentReviewLookup;
	private final ReviewItemRepository reviewItemRepository;
	private final ChecklistItemRepository checklistItemRepository;
	private final WebLinks webLinks;
	private final Optional<ReplayDeadline> replayDeadline;

	@FunctionalInterface
	public interface ReplayDeadline {
		Instant forDelivery(String noticeNumber, Instant bidDeadline, Instant createdAt);
	}

	@Transactional(propagation = Propagation.MANDATORY, readOnly = true)
	public Optional<EmailOutboxRequest> current(Notification notification, Instant now) {
		TrackedNotice tracked = trackedNoticeRepository.findById(notification.getTrackedNoticeId()).orElse(null);
		if (tracked == null || tracked.getUntrackedAt() != null
				|| !tracked.getUserId().equals(notification.getUserId())) {
			return Optional.empty();
		}
		NoticeVersion version = noticeVersionRepository
				.findFirstByNotice_IdOrderByVersionNumberDesc(tracked.getNoticeId()).orElse(null);
		if (!CurrentReviewLookup.supportsNotification(version)
				|| !version.getId().equals(notification.getNoticeVersionId())) {
			return Optional.empty();
		}
		Instant expiresAt = version.getBidDeadlineAt();
		if (expiresAt != null && replayDeadline.isPresent()) {
			expiresAt = replayDeadline.get().forDelivery(
					version.getNotice().getNoticeNumber(), expiresAt, notification.getCreatedAt());
		}
		if (expiresAt != null && !expiresAt.isAfter(now)) {
			return Optional.empty();
		}
		Checklist checklist = checklistRepository.findByNoticeVersion_Id(version.getId()).orElse(null);
		CurrentReviewLookup.Match current = currentReviewLookup.find(tracked.getId(), checklist);
		if (current.status() != ReviewStatus.READY || !current.review().getId().equals(notification.getReviewId())
				|| current.review().getTriggerSource() != Review.TriggerSource.AUTO_REVISION) {
			return Optional.empty();
		}
		List<ReviewItem> items = reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(notification.getReviewId());
		int needsUpdate = count(items, ReviewItem.Status.NEEDS_UPDATE);
		int missing = count(items, ReviewItem.Status.MISSING);
		if (needsUpdate + missing == 0) {
			return Optional.empty();
		}
		RenderedEmail rendered = NotificationEmailTemplates.autoReviewActionRequired(
				new NotificationEmailTemplates.AutoReviewActionRequired(
						version.getTitle(), null, needsUpdate, missing, count(items, ReviewItem.Status.NEEDS_CONFIRMATION),
						count(items, ReviewItem.Status.SATISFIED), actionLines(items),
						webLinks.noticeDetail(tracked.getId(), "checklist")));
		return Optional.of(EmailOutboxRequest.of(tracked.getUserId(), tracked.getId(), notification.getId(),
				EmailOutbox.AUTO_REVIEW_TEMPLATE, "email:" + notification.getDedupKey(), rendered, expiresAt));
	}

	private static int count(List<ReviewItem> items, ReviewItem.Status status) {
		return (int) items.stream().filter(item -> item.getStatus() == status).count();
	}

	private List<NotificationEmailTemplates.ReviewLine> actionLines(List<ReviewItem> items) {
		List<ReviewItem> actionable = items.stream()
				.filter(item -> item.getStatus() == ReviewItem.Status.NEEDS_UPDATE
						|| item.getStatus() == ReviewItem.Status.MISSING)
				.toList();
		Map<Long, String> titles = new HashMap<>();
		List<Long> ids = actionable.stream().map(ReviewItem::getChecklistItemId).toList();
		for (ChecklistItem checklistItem : checklistItemRepository.findAllById(ids)) {
			titles.put(checklistItem.getId(), checklistItem.getTitle());
		}
		List<NotificationEmailTemplates.ReviewLine> lines = new ArrayList<>(actionable.size());
		for (ReviewItem item : actionable) {
			String status = item.getStatus() == ReviewItem.Status.NEEDS_UPDATE ? "보완 필요" : "미확인";
			String title = titles.getOrDefault(item.getChecklistItemId(), "제출 요건");
			lines.add(new NotificationEmailTemplates.ReviewLine(title, status, item.getNextAction()));
		}
		return lines;
	}
}
