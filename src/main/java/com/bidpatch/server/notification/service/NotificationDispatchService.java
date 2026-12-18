package com.bidpatch.server.notification.service;

import com.bidpatch.server.mail.NotificationEmailTemplates;
import com.bidpatch.server.mail.RenderedEmail;
import com.bidpatch.server.mail.WebLinks;
import com.bidpatch.server.mail.outbox.EmailOutboxRequest;
import com.bidpatch.server.mail.outbox.EmailOutboxService;
import com.bidpatch.server.notice.change.domain.ChangeItem;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationTargetTab;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class NotificationDispatchService {

	private static final Logger log = LoggerFactory.getLogger(NotificationDispatchService.class);

	private final NotificationRepository notificationRepository;
	private final TrackedNoticeRepository trackedNoticeRepository;
	private final ReviewItemRepository reviewItemRepository;
	private final ChecklistItemRepository checklistItemRepository;
	private final NoticeChangeRepository noticeChangeRepository;
	private final EmailOutboxService emailOutboxService;
	private final WebLinks webLinks;
	private final TransactionTemplate requiresNewTransaction;

	public NotificationDispatchService(
			NotificationRepository notificationRepository,
			TrackedNoticeRepository trackedNoticeRepository,
			ReviewItemRepository reviewItemRepository,
			ChecklistItemRepository checklistItemRepository,
			NoticeChangeRepository noticeChangeRepository,
			EmailOutboxService emailOutboxService,
			WebLinks webLinks,
			PlatformTransactionManager transactionManager
	) {
		this.notificationRepository = notificationRepository;
		this.trackedNoticeRepository = trackedNoticeRepository;
		this.reviewItemRepository = reviewItemRepository;
		this.checklistItemRepository = checklistItemRepository;
		this.noticeChangeRepository = noticeChangeRepository;
		this.emailOutboxService = emailOutboxService;
		this.webLinks = webLinks;
		TransactionTemplate template = new TransactionTemplate(transactionManager);
		template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.requiresNewTransaction = template;
	}

	public void notifyChecklistReady(
			Long noticeId,
			Long noticeVersionId,
			Long checklistId,
			String noticeTitle,
			int itemCount,
			Instant now
	) {
		try {
			List<TrackedNotice> activeTrackers = trackedNoticeRepository
					.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(noticeId);
			String body = buildBody(noticeTitle, "제출 요건 " + itemCount + "건이 정리되었습니다.");
			for (TrackedNotice tracked : activeTrackers) {
				String dedupKey = "checklist-ready:" + tracked.getUserId() + ":" + checklistId;
				saveIdempotently(new Notification(
						tracked.getUserId(),
						tracked.getId(),
						NotificationType.CHECKLIST_READY,
						"제출 체크리스트가 준비되었습니다",
						body,
						NotificationTargetTab.CHECKLIST,
						noticeVersionId,
						null,
						null,
						dedupKey,
						now
				));
			}
		} catch (RuntimeException exception) {
			log.warn("체크리스트 완료 알림 생성에 실패했습니다 (noticeId={}, checklistId={})",
					noticeId, checklistId, exception);
		}
	}

	public void notifyChecklistFailed(
			Long noticeId,
			Long noticeVersionId,
			Long checklistId,
			int attemptNumber,
			String noticeTitle,
			String failureDetail,
			Instant now
	) {
		try {
			List<TrackedNotice> activeTrackers = trackedNoticeRepository
					.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(noticeId);
			String body = buildBody(noticeTitle, fallback(failureDetail, "공고 원문을 분석하지 못했습니다."));
			for (TrackedNotice tracked : activeTrackers) {
				String dedupKey = "checklist-failed:" + tracked.getUserId() + ":" + checklistId + ":" + attemptNumber;
				saveIdempotently(new Notification(
						tracked.getUserId(),
						tracked.getId(),
						NotificationType.CHECKLIST_FAILED,
						"체크리스트 생성에 실패했습니다",
						body,
						NotificationTargetTab.CHECKLIST,
						noticeVersionId,
						null,
						null,
						dedupKey,
						now
				));
			}
		} catch (RuntimeException exception) {
			log.warn("체크리스트 실패 알림 생성에 실패했습니다 (noticeId={}, checklistId={})",
					noticeId, checklistId, exception);
		}
	}

	public void notifyRevisionReady(
			Long noticeId,
			Long toVersionId,
			Long changeId,
			String officialRevision,
			String noticeTitle,
			int changeCount,
			int checklistItemCount,
			Set<Long> autoReviewTrackedNoticeIds,
			Instant now
	) {
		try {
			List<TrackedNotice> activeTrackers = trackedNoticeRepository
					.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(noticeId);
			String title = officialRevision != null && !officialRevision.isBlank()
					? "정정공고(" + officialRevision.strip() + ")가 반영되었습니다"
					: "정정공고가 반영되었습니다";
			RevisionMailContext mailContext = activeTrackers.isEmpty() ? null : loadRevisionMailContext(changeId);
			for (TrackedNotice tracked : activeTrackers) {
				boolean autoReviewStarted = autoReviewTrackedNoticeIds != null
						&& autoReviewTrackedNoticeIds.contains(tracked.getId());
				String summary = "변경 " + changeCount + "건 · 요건 " + checklistItemCount + "건 반영";
				if (autoReviewStarted) {
					summary = summary + " · 기존 서류 자동 재검토 시작";
				}
				String dedupKey = "revision-ready:" + tracked.getUserId() + ":" + changeId;
				Function<Notification, Optional<EmailOutboxRequest>> mail = saved -> {
					RenderedEmail rendered = NotificationEmailTemplates.revisionReady(
							new NotificationEmailTemplates.RevisionReady(
									noticeTitle,
									mailContext == null ? null : mailContext.noticeNumber(),
									officialRevision,
									changeCount,
									mailContext == null ? List.of() : mailContext.changes(),
									autoReviewStarted,
									webLinks.noticeDetail(tracked.getId(), "changes")
							));
					return Optional.of(EmailOutboxRequest.of(saved.getUserId(), tracked.getId(), saved.getId(),
							NotificationType.REVISION_READY.name(), "email:" + saved.getDedupKey(), rendered, null));
				};
				saveIdempotently(mail, now, new Notification(
						tracked.getUserId(),
						tracked.getId(),
						NotificationType.REVISION_READY,
						title,
						buildBody(noticeTitle, summary),
						NotificationTargetTab.CHANGES,
						toVersionId,
						changeId,
						null,
						dedupKey,
						now
				));
			}
		} catch (RuntimeException exception) {
			log.warn("정정공고 완료 알림 생성에 실패했습니다 (noticeId={}, changeId={})",
					noticeId, changeId, exception);
		}
	}

	public void notifyRevisionFailed(
			Long noticeId,
			Long toVersionId,
			Long changeId,
			int attemptNumber,
			String noticeTitle,
			String failureDetail,
			Instant now
	) {
		try {
			List<TrackedNotice> activeTrackers = trackedNoticeRepository
					.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(noticeId);
			String body = buildBody(noticeTitle, fallback(failureDetail, "정정공고 전후 비교를 완료하지 못했습니다."));
			for (TrackedNotice tracked : activeTrackers) {
				String dedupKey = "revision-failed:" + tracked.getUserId() + ":" + changeId + ":" + attemptNumber;
				saveIdempotently(new Notification(
						tracked.getUserId(),
						tracked.getId(),
						NotificationType.REVISION_FAILED,
						"정정공고 비교에 실패했습니다",
						body,
						NotificationTargetTab.CHANGES,
						toVersionId,
						changeId,
						null,
						dedupKey,
						now
				));
			}
		} catch (RuntimeException exception) {
			log.warn("정정공고 실패 알림 생성에 실패했습니다 (noticeId={}, changeId={})",
					noticeId, changeId, exception);
		}
	}

	public void notifyReviewReady(
			Long trackedNoticeId,
			Long noticeVersionId,
			Long reviewId,
			Review.TriggerSource triggerSource,
			String noticeTitle,
			Instant now
	) {
		try {
			TrackedNotice tracked = trackedNoticeRepository.findById(trackedNoticeId).orElse(null);
			if (tracked == null || tracked.getUntrackedAt() != null) {
				return;
			}
			List<ReviewItem> items = reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(reviewId);
			int needsUpdate = 0;
			int missing = 0;
			int needsConfirmation = 0;
			int satisfied = 0;
			for (ReviewItem item : items) {
				switch (item.getStatus()) {
					case NEEDS_UPDATE -> needsUpdate++;
					case MISSING -> missing++;
					case NEEDS_CONFIRMATION -> needsConfirmation++;
					case SATISFIED -> satisfied++;
				}
			}

			boolean autoRevision = triggerSource == Review.TriggerSource.AUTO_REVISION;
			boolean actionRequired = needsUpdate + missing > 0;
			NotificationType type;
			String title;
			if (autoRevision && actionRequired) {
				type = NotificationType.AUTO_REVIEW_ACTION_REQUIRED;
				title = "정정 후 서류 보완이 필요합니다";
			} else if (autoRevision) {
				type = NotificationType.AUTO_REVIEW_READY;
				title = "정정 후 서류 자동 재검토가 완료되었습니다";
			} else {
				type = NotificationType.REVIEW_READY;
				title = "서류 검토가 완료되었습니다";
			}

			String summary = formatReviewCounts(needsUpdate, missing, needsConfirmation, satisfied);
			String dedupKey = "review-ready:" + tracked.getUserId() + ":" + reviewId;
			Function<Notification, Optional<EmailOutboxRequest>> mail = null;
			if (type == NotificationType.AUTO_REVIEW_ACTION_REQUIRED) {
				List<NotificationEmailTemplates.ReviewLine> lines = actionLines(items);
				int[] counts = {needsUpdate, missing, needsConfirmation, satisfied};
				mail = saved -> {
					RenderedEmail rendered = NotificationEmailTemplates.autoReviewActionRequired(
							new NotificationEmailTemplates.AutoReviewActionRequired(
									noticeTitle, null, counts[0], counts[1], counts[2], counts[3], lines,
									webLinks.noticeDetail(tracked.getId(), "checklist")
							));
					return Optional.of(EmailOutboxRequest.of(saved.getUserId(), tracked.getId(), saved.getId(),
							NotificationType.AUTO_REVIEW_ACTION_REQUIRED.name(), "email:" + saved.getDedupKey(),
							rendered, null));
				};
			}
			saveIdempotently(mail, now, new Notification(
					tracked.getUserId(),
					tracked.getId(),
					type,
					title,
					buildBody(noticeTitle, summary),
					NotificationTargetTab.CHECKLIST,
					noticeVersionId,
					null,
					reviewId,
					dedupKey,
					now
			));
		} catch (RuntimeException exception) {
			log.warn("서류 검토 완료 알림 생성에 실패했습니다 (trackedNoticeId={}, reviewId={})",
					trackedNoticeId, reviewId, exception);
		}
	}

	public void notifyReviewFailed(
			Long trackedNoticeId,
			Long noticeVersionId,
			Long reviewId,
			int attemptNumber,
			String noticeTitle,
			String failureDetail,
			Instant now
	) {
		try {
			TrackedNotice tracked = trackedNoticeRepository.findById(trackedNoticeId).orElse(null);
			if (tracked == null || tracked.getUntrackedAt() != null) {
				return;
			}
			String body = buildBody(noticeTitle, fallback(failureDetail, "제출 서류를 검토하지 못했습니다."));
			String dedupKey = "review-failed:" + tracked.getUserId() + ":" + reviewId + ":" + attemptNumber;
			saveIdempotently(new Notification(
					tracked.getUserId(),
					tracked.getId(),
					NotificationType.REVIEW_FAILED,
					"서류 검토에 실패했습니다",
					body,
					NotificationTargetTab.CHECKLIST,
					noticeVersionId,
					null,
					reviewId,
					dedupKey,
					now
			));
		} catch (RuntimeException exception) {
			log.warn("서류 검토 실패 알림 생성에 실패했습니다 (trackedNoticeId={}, reviewId={})",
					trackedNoticeId, reviewId, exception);
		}
	}

	public void notifyCollectionFailed(
			Long noticeId,
			String noticeLabel,
			String sourceKey,
			String failureDetail,
			Instant now
	) {
		try {
			List<TrackedNotice> activeTrackers = trackedNoticeRepository
					.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(noticeId);
			String body = buildBody(noticeLabel, fallback(failureDetail, "공고 원문을 수집하지 못했습니다."));
			for (TrackedNotice tracked : activeTrackers) {
				String dedupKey = "collection-failed:" + tracked.getUserId() + ":" + noticeId + ":" + sourceKey;
				saveIdempotently(new Notification(
						tracked.getUserId(),
						tracked.getId(),
						NotificationType.COLLECTION_FAILED,
						"공고 원문 수집에 실패했습니다",
						body,
						NotificationTargetTab.CHECKLIST,
						null,
						null,
						null,
						dedupKey,
						now
				));
			}
		} catch (RuntimeException exception) {
			log.warn("공고 수집 실패 알림 생성에 실패했습니다 (noticeId={}, sourceKey={})",
					noticeId, sourceKey, exception);
		}
	}

	private void saveIdempotently(Notification notification) {
		saveIdempotently(null, null, notification);
	}

	/**
	 * 인앱 알림을 저장하고, {@code mail}이 있으면 같은 트랜잭션에서 메일을 대기열에 넣는다.
	 * 메일 때문에 저장이 실패하면 메일 없이 알림만 다시 저장한다.
	 */
	private void saveIdempotently(
			Function<Notification, Optional<EmailOutboxRequest>> mail,
			Instant now,
			Notification notification
	) {
		try {
			requiresNewTransaction.executeWithoutResult(status -> {
				if (notificationRepository.existsByDedupKey(notification.getDedupKey())) {
					return;
				}
				Notification saved = notificationRepository.saveAndFlush(notification);
				if (mail != null && saved != null) {
					mail.apply(saved).ifPresent(request -> emailOutboxService.enqueue(request, now));
				}
			});
		} catch (DataIntegrityViolationException ignored) {
			// Concurrent dispatch with the same dedupKey is idempotent.
		} catch (RuntimeException exception) {
			if (mail == null) {
				throw exception;
			}
			log.warn("알림 메일을 대기열에 넣지 못해 인앱 알림만 저장합니다 (dedupKey={})",
					notification.getDedupKey(), exception);
			saveIdempotently(null, null, notification);
		}
	}

	private RevisionMailContext loadRevisionMailContext(Long changeId) {
		try {
			return requiresNewTransaction.execute(status -> {
				Optional<NoticeChange> change = noticeChangeRepository.findById(changeId);
				if (change.isEmpty()) {
					return null;
				}
				List<NotificationEmailTemplates.ChangeLine> lines = new ArrayList<>();
				List<ChangeItem> items = change.get().getChanges();
				if (items != null) {
					for (ChangeItem item : items) {
						lines.add(new NotificationEmailTemplates.ChangeLine(categoryLabel(item.category()), item.summary()));
					}
				}
				String noticeNumber = change.get().getToVersion().getNotice().getNoticeNumber();
				return new RevisionMailContext(noticeNumber, lines);
			});
		} catch (RuntimeException exception) {
			log.warn("정정 메일 내용을 읽지 못했습니다 (changeId={})", changeId, exception);
			return null;
		}
	}

	private List<NotificationEmailTemplates.ReviewLine> actionLines(List<ReviewItem> items) {
		List<ReviewItem> actionable = items.stream()
				.filter(item -> item.getStatus() == ReviewItem.Status.NEEDS_UPDATE
						|| item.getStatus() == ReviewItem.Status.MISSING)
				.toList();
		Map<Long, String> titles = new HashMap<>();
		try {
			List<Long> ids = actionable.stream().map(ReviewItem::getChecklistItemId).toList();
			for (ChecklistItem checklistItem : checklistItemRepository.findAllById(ids)) {
				titles.put(checklistItem.getId(), checklistItem.getTitle());
			}
		} catch (RuntimeException exception) {
			log.warn("보완 필요 메일의 항목 제목을 읽지 못했습니다", exception);
		}
		List<NotificationEmailTemplates.ReviewLine> lines = new ArrayList<>(actionable.size());
		for (ReviewItem item : actionable) {
			String status = item.getStatus() == ReviewItem.Status.NEEDS_UPDATE ? "보완 필요" : "미확인";
			String title = titles.getOrDefault(item.getChecklistItemId(), "제출 요건");
			lines.add(new NotificationEmailTemplates.ReviewLine(title, status, item.getNextAction()));
		}
		return lines;
	}

	static String categoryLabel(ChangeItem.Category category) {
		if (category == null) {
			return "일반 변경";
		}
		return switch (category) {
			case REQUIREMENT -> "요건 변경";
			case ELIGIBILITY -> "자격 변경";
			case DEADLINE -> "마감 변경";
			case DOCUMENT -> "첨부 변경";
			case RESUBMISSION -> "재제출 안내";
			case GENERAL -> "일반 변경";
		};
	}

	private record RevisionMailContext(String noticeNumber, List<NotificationEmailTemplates.ChangeLine> changes) {
	}

	private static String formatReviewCounts(int needsUpdate, int missing, int needsConfirmation, int satisfied) {
		List<String> parts = new ArrayList<>(4);
		if (needsUpdate > 0) {
			parts.add("보완 필요 " + needsUpdate + "건");
		}
		if (missing > 0) {
			parts.add("미확인 " + missing + "건");
		}
		if (needsConfirmation > 0) {
			parts.add("확인 필요 " + needsConfirmation + "건");
		}
		if (satisfied > 0) {
			parts.add("충족 " + satisfied + "건");
		}
		if (parts.isEmpty()) {
			return "검토 결과를 확인해 주세요.";
		}
		return String.join(" · ", parts);
	}

	private static String buildBody(String label, String detail) {
		if (label == null || label.isBlank()) {
			return detail;
		}
		return label.strip() + " · " + detail;
	}

	private static String fallback(String value, String defaultMessage) {
		return value == null || value.isBlank() ? defaultMessage : value.strip();
	}
}
