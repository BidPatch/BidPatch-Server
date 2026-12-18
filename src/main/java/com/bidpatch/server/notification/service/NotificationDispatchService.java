package com.bidpatch.server.notification.service;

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
import java.util.List;
import java.util.Set;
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
	private final TransactionTemplate requiresNewTransaction;

	public NotificationDispatchService(
			NotificationRepository notificationRepository,
			TrackedNoticeRepository trackedNoticeRepository,
			ReviewItemRepository reviewItemRepository,
			PlatformTransactionManager transactionManager
	) {
		this.notificationRepository = notificationRepository;
		this.trackedNoticeRepository = trackedNoticeRepository;
		this.reviewItemRepository = reviewItemRepository;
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
			for (TrackedNotice tracked : activeTrackers) {
				String summary = "변경 " + changeCount + "건 · 요건 " + checklistItemCount + "건 반영";
				if (autoReviewTrackedNoticeIds != null && autoReviewTrackedNoticeIds.contains(tracked.getId())) {
					summary = summary + " · 기존 서류 자동 재검토 시작";
				}
				String dedupKey = "revision-ready:" + tracked.getUserId() + ":" + changeId;
				saveIdempotently(new Notification(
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
			saveIdempotently(new Notification(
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
		try {
			requiresNewTransaction.executeWithoutResult(status -> {
				if (notificationRepository.existsByDedupKey(notification.getDedupKey())) {
					return;
				}
				notificationRepository.saveAndFlush(notification);
			});
		} catch (DataIntegrityViolationException ignored) {
			// Concurrent dispatch with the same dedupKey is idempotent.
		}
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
