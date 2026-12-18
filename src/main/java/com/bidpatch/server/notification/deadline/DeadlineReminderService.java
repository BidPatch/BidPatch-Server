package com.bidpatch.server.notification.deadline;

import com.bidpatch.server.mail.NotificationEmailTemplates;
import com.bidpatch.server.mail.RenderedEmail;
import com.bidpatch.server.mail.WebLinks;
import com.bidpatch.server.mail.outbox.EmailOutboxRequest;
import com.bidpatch.server.mail.outbox.EmailOutboxService;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationTargetTab;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.repository.SubmissionMarkRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 24시간 안에 다가오는 입찰 마감과 체크리스트 항목별 제출 기한을 알린다.
 * 제출 단위를 모두 제출 완료로 표시했고 최근 검토에 보완 필요·미확인이 없으면 알리지 않는다.
 * 한 번 알린 마감 시각은 {@code deadline_reminders}에 남겨 다시 알리지 않는다.
 */
@Service
public class DeadlineReminderService {

	static final Duration WINDOW = Duration.ofHours(24);
	private static final Logger log = LoggerFactory.getLogger(DeadlineReminderService.class);

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final ChecklistRepository checklistRepository;
	private final ChecklistItemRepository checklistItemRepository;
	private final SubmissionMarkRepository submissionMarkRepository;
	private final ReviewRepository reviewRepository;
	private final ReviewItemRepository reviewItemRepository;
	private final DeadlineReminderRepository deadlineReminderRepository;
	private final NotificationRepository notificationRepository;
	private final EmailOutboxService emailOutboxService;
	private final WebLinks webLinks;
	private final TransactionTemplate readTransaction;
	private final TransactionTemplate writeTransaction;
	private final boolean enabled;
	private final Clock clock;

	@Autowired
	public DeadlineReminderService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			ChecklistRepository checklistRepository,
			ChecklistItemRepository checklistItemRepository,
			SubmissionMarkRepository submissionMarkRepository,
			ReviewRepository reviewRepository,
			ReviewItemRepository reviewItemRepository,
			DeadlineReminderRepository deadlineReminderRepository,
			NotificationRepository notificationRepository,
			EmailOutboxService emailOutboxService,
			WebLinks webLinks,
			PlatformTransactionManager transactionManager,
			@Value("${bidpatch.deadline-reminder.enabled:true}") boolean enabled
	) {
		this(trackedNoticeRepository, noticeVersionRepository, checklistRepository, checklistItemRepository,
				submissionMarkRepository, reviewRepository, reviewItemRepository, deadlineReminderRepository,
				notificationRepository, emailOutboxService, webLinks, transactionManager, enabled, Clock.systemUTC());
	}

	DeadlineReminderService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			ChecklistRepository checklistRepository,
			ChecklistItemRepository checklistItemRepository,
			SubmissionMarkRepository submissionMarkRepository,
			ReviewRepository reviewRepository,
			ReviewItemRepository reviewItemRepository,
			DeadlineReminderRepository deadlineReminderRepository,
			NotificationRepository notificationRepository,
			EmailOutboxService emailOutboxService,
			WebLinks webLinks,
			PlatformTransactionManager transactionManager,
			boolean enabled,
			Clock clock
	) {
		this.trackedNoticeRepository = trackedNoticeRepository;
		this.noticeVersionRepository = noticeVersionRepository;
		this.checklistRepository = checklistRepository;
		this.checklistItemRepository = checklistItemRepository;
		this.submissionMarkRepository = submissionMarkRepository;
		this.reviewRepository = reviewRepository;
		this.reviewItemRepository = reviewItemRepository;
		this.deadlineReminderRepository = deadlineReminderRepository;
		this.notificationRepository = notificationRepository;
		this.emailOutboxService = emailOutboxService;
		this.webLinks = webLinks;
		this.readTransaction = new TransactionTemplate(transactionManager);
		this.readTransaction.setReadOnly(true);
		this.writeTransaction = new TransactionTemplate(transactionManager);
		this.writeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.enabled = enabled;
		this.clock = clock;
	}

	@Scheduled(cron = "${bidpatch.deadline-reminder.cron:0 10 * * * *}", zone = "Asia/Seoul")
	public void runHourly() {
		if (!enabled) {
			return;
		}
		try {
			int sent = remindDue();
			if (sent > 0) {
				log.info("마감 리마인더 {}건을 만들었습니다", sent);
			}
		} catch (RuntimeException exception) {
			log.warn("마감 리마인더 실행에 실패했습니다", exception);
		}
	}

	/** 지금부터 24시간 안의 마감을 찾아 추적 사용자마다 한 번씩 알린다. 만든 알림 수를 돌려준다. */
	public int remindDue() {
		Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
		int created = 0;
		for (Long noticeId : trackedNoticeRepository.findActivelyTrackedOpenNoticeIds()) {
			try {
				List<Candidate> candidates = readTransaction.execute(status -> collect(noticeId, now));
				for (Candidate candidate : candidates == null ? List.<Candidate>of() : candidates) {
					if (save(candidate, now)) {
						created++;
					}
				}
			} catch (RuntimeException exception) {
				log.warn("마감 리마인더를 만들지 못했습니다 (noticeId={})", noticeId, exception);
			}
		}
		return created;
	}

	private List<Candidate> collect(Long noticeId, Instant now) {
		Optional<NoticeVersion> latest = noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(noticeId);
		if (latest.isEmpty()) {
			return List.of();
		}
		NoticeVersion version = latest.get();
		Instant windowEnd = now.plus(WINDOW);
		Optional<Checklist> checklist = checklistRepository.findByNoticeVersion_Id(version.getId());
		boolean checklistReady = checklist.isPresent() && checklist.get().getStatus() == Checklist.Status.READY;

		TreeMap<Instant, List<ChecklistItem>> dueItems = new TreeMap<>();
		Instant bidDeadline = normalize(version.getBidDeadlineAt());
		boolean bidInWindow = inWindow(bidDeadline, now, windowEnd);
		if (bidInWindow) {
			dueItems.put(bidDeadline, new ArrayList<>());
		}
		if (checklistReady) {
			for (ChecklistItem item : checklistItemRepository.findByChecklist_IdOrderByPositionAsc(checklist.get().getId())) {
				Instant due = normalize(item.getDueAt());
				if (inWindow(due, now, windowEnd)) {
					dueItems.computeIfAbsent(due, key -> new ArrayList<>()).add(item);
				}
			}
		}
		if (dueItems.isEmpty()) {
			return List.of();
		}

		List<SubmissionUnit> units = checklistReady && checklist.get().getSubmissionUnits() != null
				? checklist.get().getSubmissionUnits() : List.of();
		String revisionKey = DeadlineReminder.revisionKey(version.getOfficialRevision());
		List<Candidate> candidates = new ArrayList<>();
		for (TrackedNotice tracked : trackedNoticeRepository.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(noticeId)) {
			Set<Instant> alreadySent = new HashSet<>();
			for (Instant due : deadlineReminderRepository.findDueAts(tracked.getId(), revisionKey)) {
				alreadySent.add(normalize(due));
			}
			TreeMap<Instant, List<ChecklistItem>> pending = new TreeMap<>(dueItems);
			pending.keySet().removeAll(alreadySent);
			if (pending.isEmpty()) {
				continue;
			}

			Set<String> marked = new HashSet<>();
			for (SubmissionMark mark : submissionMarkRepository
					.findByIdTrackedNoticeIdAndIdOfficialRevision(tracked.getId(), revisionKey)) {
				marked.add(mark.getId().unitCode());
			}
			List<String> unsubmitted = units.stream()
					.filter(unit -> !marked.contains(unit.unitCode().name()))
					.map(SubmissionUnit::label)
					.toList();
			Map<Long, ReviewItem.Status> reviewStatuses = checklistReady
					? latestReviewStatuses(tracked.getId(), checklist.get().getId()) : Map.of();
			int actionRequired = (int) reviewStatuses.values().stream()
					.filter(status -> status == ReviewItem.Status.NEEDS_UPDATE || status == ReviewItem.Status.MISSING)
					.count();
			boolean submissionUnknown = !checklistReady || units.isEmpty();
			if (unsubmitted.isEmpty() && actionRequired == 0 && !submissionUnknown) {
				continue;
			}

			List<NotificationEmailTemplates.DeadlineLine> lines = new ArrayList<>();
			for (Map.Entry<Instant, List<ChecklistItem>> entry : pending.entrySet()) {
				List<NotificationEmailTemplates.DeadlineItemLine> itemLines = new ArrayList<>();
				for (ChecklistItem item : entry.getValue()) {
					itemLines.add(new NotificationEmailTemplates.DeadlineItemLine(item.getTitle(),
							statusLabel(reviewStatuses.get(item.getId())), item.getSubmissionMethod(),
							item.getRequiredDocuments()));
				}
				boolean isBid = bidInWindow && entry.getKey().equals(bidDeadline);
				lines.add(new NotificationEmailTemplates.DeadlineLine(entry.getKey(), isBid, itemLines));
			}
			candidates.add(new Candidate(tracked.getUserId(), tracked.getId(), version.getId(), revisionKey,
					version.getTitle(), version.getNotice().getNoticeNumber(), lines, unsubmitted, actionRequired,
					submissionUnknown));
		}
		return candidates;
	}

	private Map<Long, ReviewItem.Status> latestReviewStatuses(Long trackedNoticeId, Long checklistId) {
		Optional<Review> review = reviewRepository.findFirstByTrackedNoticeIdAndChecklistIdOrderByIdDesc(
				trackedNoticeId, checklistId);
		if (review.isEmpty() || review.get().getStatus() != Review.Status.READY) {
			return Map.of();
		}
		Map<Long, ReviewItem.Status> statuses = new HashMap<>();
		for (ReviewItem item : reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(review.get().getId())) {
			statuses.put(item.getChecklistItemId(), item.getStatus());
		}
		return statuses;
	}

	private boolean save(Candidate candidate, Instant now) {
		Instant earliest = candidate.deadlines().get(0).dueAt();
		boolean includesBid = candidate.deadlines().stream().anyMatch(NotificationEmailTemplates.DeadlineLine::bidDeadline);
		String dedupKey = "deadline:" + candidate.userId() + ":" + candidate.trackedNoticeId() + ":"
				+ candidate.revisionKey() + ":" + earliest.getEpochSecond();
		try {
			Boolean created = writeTransaction.execute(status -> {
				if (notificationRepository.existsByDedupKey(dedupKey)) {
					recordReminders(candidate, null, now);
					return false;
				}
				Notification notification = notificationRepository.saveAndFlush(new Notification(
						candidate.userId(),
						candidate.trackedNoticeId(),
						NotificationType.DEADLINE_APPROACHING,
						includesBid ? "입찰 마감이 24시간 안으로 다가왔습니다" : "제출 기한이 24시간 안으로 다가왔습니다",
						notificationBody(candidate, earliest),
						NotificationTargetTab.SUBMISSION,
						candidate.noticeVersionId(),
						null,
						null,
						dedupKey,
						now
				));
				recordReminders(candidate, notification.getId(), now);
				RenderedEmail rendered = NotificationEmailTemplates.deadlineApproaching(
						new NotificationEmailTemplates.DeadlineApproaching(candidate.noticeTitle(),
								candidate.noticeNumber(), candidate.deadlines(), candidate.unsubmittedUnits(),
								candidate.actionRequiredCount(), candidate.submissionUnknown(),
								webLinks.noticeDetail(candidate.trackedNoticeId(), "submission")));
				emailOutboxService.enqueue(EmailOutboxRequest.of(candidate.userId(), candidate.trackedNoticeId(),
						notification.getId(), NotificationType.DEADLINE_APPROACHING.name(), "email:" + dedupKey,
						rendered, earliest), now);
				return true;
			});
			return Boolean.TRUE.equals(created);
		} catch (DataIntegrityViolationException duplicate) {
			log.debug("이미 만든 마감 리마인더입니다 (dedupKey={})", dedupKey, duplicate);
			return false;
		}
	}

	private void recordReminders(Candidate candidate, Long notificationId, Instant now) {
		for (NotificationEmailTemplates.DeadlineLine line : candidate.deadlines()) {
			deadlineReminderRepository.save(new DeadlineReminder(candidate.trackedNoticeId(), candidate.revisionKey(),
					line.dueAt(), line.bidDeadline(), notificationId, now));
		}
		deadlineReminderRepository.flush();
	}

	private static String notificationBody(Candidate candidate, Instant earliest) {
		List<String> parts = new ArrayList<>();
		parts.add(NotificationEmailTemplates.formatDue(earliest) + " 마감");
		int itemCount = candidate.deadlines().stream().mapToInt(line -> line.items().size()).sum();
		if (itemCount > 0) {
			parts.add("기한 항목 " + itemCount + "건");
		}
		if (!candidate.unsubmittedUnits().isEmpty()) {
			parts.add("미제출 " + candidate.unsubmittedUnits().size() + "건");
		}
		if (candidate.actionRequiredCount() > 0) {
			parts.add("보완 필요 " + candidate.actionRequiredCount() + "건");
		}
		String title = candidate.noticeTitle() == null ? "" : candidate.noticeTitle().strip();
		return (title.isEmpty() ? "" : title + " · ") + String.join(" · ", parts);
	}

	static String statusLabel(ReviewItem.Status status) {
		if (status == null) {
			return "검토 전";
		}
		return switch (status) {
			case SATISFIED -> "충족";
			case NEEDS_UPDATE -> "보완 필요";
			case MISSING -> "미확인";
			case NEEDS_CONFIRMATION -> "확인 필요";
		};
	}

	private static boolean inWindow(Instant due, Instant now, Instant windowEnd) {
		return due != null && due.isAfter(now) && !due.isAfter(windowEnd);
	}

	private static Instant normalize(Instant instant) {
		return instant == null ? null : instant.truncatedTo(ChronoUnit.SECONDS);
	}

	private record Candidate(
			Long userId,
			Long trackedNoticeId,
			Long noticeVersionId,
			String revisionKey,
			String noticeTitle,
			String noticeNumber,
			List<NotificationEmailTemplates.DeadlineLine> deadlines,
			List<String> unsubmittedUnits,
			int actionRequiredCount,
			boolean submissionUnknown
	) {
	}
}
