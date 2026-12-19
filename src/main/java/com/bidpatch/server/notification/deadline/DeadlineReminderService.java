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
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.dto.ReviewStatus;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.service.CurrentReviewLookup;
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
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 24시간 안에 다가오는 입찰 마감과 체크리스트 항목별 제출 기한을 알린다.
 * 제출 단위를 모두 제출 완료로 표시했고 현재 서류 검토에 보완 필요·미확인이 없으면 알리지 않는다.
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
	private final CurrentReviewLookup currentReviewLookup;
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
			CurrentReviewLookup currentReviewLookup,
			ReviewItemRepository reviewItemRepository,
			DeadlineReminderRepository deadlineReminderRepository,
			NotificationRepository notificationRepository,
			EmailOutboxService emailOutboxService,
			WebLinks webLinks,
			PlatformTransactionManager transactionManager,
			@Value("${bidpatch.deadline-reminder.enabled:true}") boolean enabled
	) {
		this(trackedNoticeRepository, noticeVersionRepository, checklistRepository, checklistItemRepository,
				submissionMarkRepository, currentReviewLookup, reviewItemRepository, deadlineReminderRepository,
				notificationRepository, emailOutboxService, webLinks, transactionManager, enabled, Clock.systemUTC());
	}

	DeadlineReminderService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			ChecklistRepository checklistRepository,
			ChecklistItemRepository checklistItemRepository,
			SubmissionMarkRepository submissionMarkRepository,
			CurrentReviewLookup currentReviewLookup,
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
		this.currentReviewLookup = currentReviewLookup;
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
		return remindDue(decision -> {});
	}

	/** 저장 트랜잭션이 끝난 뒤 적용한 판단을 전달한다. 예외가 난 처리는 업무 해결로 간주하지 않는다. */
	public int remindDue(Consumer<Decision> observer) {
		int created = 0;
		for (Long noticeId : trackedNoticeRepository.findActivelyTrackedOpenNoticeIds()) {
			try {
				List<Long> trackerIds = readTransaction.execute(status -> {
					if (upcoming(noticeId, now()).isEmpty()) {
						return List.of();
					}
					return trackedNoticeRepository.findActiveIdsByNoticeId(noticeId);
				});
				for (Long trackerId : trackerIds == null ? List.<Long>of() : trackerIds) {
					Decision decision = writeTransaction.execute(status -> evaluateAndSave(trackerId));
					if (decision != null) {
						observer.accept(decision);
						if (decision.created()) {
							created++;
						}
					}
				}
			} catch (RuntimeException exception) {
				log.warn("마감 리마인더를 만들지 못했습니다 (noticeId={})", noticeId, exception);
			}
		}
		return created;
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS);
	}

	private Decision evaluateAndSave(Long trackedNoticeId) {
		// 제출 표시·서류 변경과 같은 잠금 순서로, 수집 이후 바뀐 상태를 새로 읽는다.
		TrackedNotice tracked = trackedNoticeRepository.findByIdForUpdate(trackedNoticeId).orElse(null);
		if (tracked == null || tracked.getUntrackedAt() != null) {
			return null;
		}
		Instant now = now();
		Upcoming upcoming = upcoming(tracked.getNoticeId(), now).orElse(null);
		if (upcoming == null) {
			return null;
		}
		Set<Instant> pending = new HashSet<>(upcoming.dueItems().keySet());
		for (Instant due : deadlineReminderRepository.findDueAts(trackedNoticeId, upcoming.revisionKey())) {
			pending.remove(normalize(due));
		}
		Candidate candidate = evaluate(tracked, upcoming, pending.isEmpty() ? upcoming.dueItems().keySet() : pending);
		if (pending.isEmpty()) {
			return candidate.decision("ALREADY_REMINDED", false);
		}
		if (!candidate.needsReminder()) {
			return candidate.decision(candidate.reviewStatus() == ReviewStatus.READY
					? "SUBMITTED_NO_ACTION" : "SUBMITTED_NO_CURRENT_REVIEW", false);
		}
		if (!save(candidate, now)) {
			return candidate.decision("ALREADY_REMINDED", false);
		}
		String reason = candidate.actionRequiredCount() > 0 ? "ACTION_REQUIRED"
				: candidate.submissionUnknown() ? "SUBMISSION_UNKNOWN" : "UNSUBMITTED";
		return candidate.decision(reason, true);
	}

	/** 발송과 재시도에는 해당 알림이 점유한 기한만 사용한다. 이미 저장한 기한도 검사 대상이다. */
	@Transactional(propagation = Propagation.MANDATORY, readOnly = true)
	public Optional<RenderedEmail> refreshEmail(TrackedNotice tracked, Notification notification, Instant now) {
		Upcoming upcoming = upcoming(tracked.getNoticeId(), now).orElse(null);
		if (upcoming == null || !upcoming.version().getId().equals(notification.getNoticeVersionId())) {
			return Optional.empty();
		}
		Set<Instant> original = new HashSet<>();
		for (DeadlineReminder reminder : deadlineReminderRepository.findByNotificationId(notification.getId())) {
			if (!tracked.getId().equals(reminder.getTrackedNoticeId())
					|| !upcoming.revisionKey().equals(reminder.getOfficialRevision())) {
				return Optional.empty();
			}
			original.add(normalize(reminder.getDueAt()));
		}
		original.retainAll(upcoming.dueItems().keySet());
		if (original.isEmpty()) {
			return Optional.empty();
		}
		Candidate candidate = evaluate(tracked, upcoming, original);
		return candidate.needsReminder() ? Optional.of(render(candidate)) : Optional.empty();
	}

	private Optional<Upcoming> upcoming(Long noticeId, Instant now) {
		NoticeVersion version = noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(noticeId)
				.orElse(null);
		if (!CurrentReviewLookup.supportsNotification(version)) {
			return Optional.empty();
		}
		Instant windowEnd = now.plus(WINDOW);
		Checklist checklist = checklistRepository.findByNoticeVersion_Id(version.getId()).orElse(null);
		boolean checklistReady = checklist != null && checklist.getStatus() == Checklist.Status.READY;
		TreeMap<Instant, List<ChecklistItem>> dueItems = new TreeMap<>();
		Instant bidDeadline = normalize(version.getBidDeadlineAt());
		boolean bidInWindow = inWindow(bidDeadline, now, windowEnd);
		if (bidInWindow) {
			dueItems.put(bidDeadline, new ArrayList<>());
		}
		if (checklistReady) {
			for (ChecklistItem item : checklistItemRepository.findByChecklist_IdOrderByPositionAsc(checklist.getId())) {
				Instant due = normalize(item.getDueAt());
				if (inWindow(due, now, windowEnd)) {
					dueItems.computeIfAbsent(due, key -> new ArrayList<>()).add(item);
				}
			}
		}
		if (dueItems.isEmpty()) {
			return Optional.empty();
		}
		List<SubmissionUnit> units = checklistReady && checklist.getSubmissionUnits() != null
				? checklist.getSubmissionUnits() : List.of();
		return Optional.of(new Upcoming(version, checklist, units, dueItems,
				DeadlineReminder.revisionKey(version.getOfficialRevision())));
	}

	private Candidate evaluate(TrackedNotice tracked, Upcoming upcoming, Set<Instant> selected) {
		boolean submissionUnknown = upcoming.units().isEmpty() || upcoming.revisionKey().isEmpty();
		Set<String> marked = new HashSet<>();
		for (SubmissionMark mark : submissionMarkRepository
				.findByIdTrackedNoticeIdAndIdOfficialRevision(tracked.getId(), upcoming.revisionKey())) {
			marked.add(mark.getId().unitCode());
		}
		List<String> unsubmitted = submissionUnknown ? List.of() : upcoming.units().stream()
				.filter(unit -> !marked.contains(unit.unitCode().name()))
				.map(SubmissionUnit::label)
				.toList();
		CurrentReviewLookup.Match current = currentReviewLookup.find(tracked.getId(), upcoming.checklist());
		Map<Long, ReviewItem.Status> statuses = new HashMap<>();
		if (current.status() == ReviewStatus.READY) {
			for (ReviewItem item : reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(current.review().getId())) {
				statuses.put(item.getChecklistItemId(), item.getStatus());
			}
		}
		int actionRequired = (int) statuses.values().stream()
				.filter(status -> status == ReviewItem.Status.NEEDS_UPDATE || status == ReviewItem.Status.MISSING)
				.count();

		NoticeVersion version = upcoming.version();
		Instant bidDeadline = normalize(version.getBidDeadlineAt());
		List<NotificationEmailTemplates.DeadlineLine> lines = new ArrayList<>();
		for (Map.Entry<Instant, List<ChecklistItem>> entry : upcoming.dueItems().entrySet()) {
			if (!selected.contains(entry.getKey())) {
				continue;
			}
			List<NotificationEmailTemplates.DeadlineItemLine> itemLines = new ArrayList<>();
			for (ChecklistItem item : entry.getValue()) {
				itemLines.add(new NotificationEmailTemplates.DeadlineItemLine(item.getTitle(),
						statusLabel(statuses.get(item.getId()), current.status()), item.getSubmissionMethod(),
						item.getRequiredDocuments()));
			}
			lines.add(new NotificationEmailTemplates.DeadlineLine(entry.getKey(), entry.getKey().equals(bidDeadline), itemLines));
		}
		return new Candidate(tracked.getUserId(), tracked.getId(), version.getId(), upcoming.revisionKey(),
				version.getTitle(), version.getNotice().getNoticeNumber(), lines, unsubmitted, actionRequired,
				submissionUnknown, current.status());
	}

	private RenderedEmail render(Candidate candidate) {
		return NotificationEmailTemplates.deadlineApproaching(
				new NotificationEmailTemplates.DeadlineApproaching(candidate.noticeTitle(),
						candidate.noticeNumber(), candidate.deadlines(), candidate.unsubmittedUnits(),
						candidate.actionRequiredCount(), candidate.submissionUnknown(),
						webLinks.noticeDetail(candidate.trackedNoticeId(), "submission")));
	}

	private boolean save(Candidate candidate, Instant now) {
		Instant earliest = candidate.deadlines().get(0).dueAt();
		// 초 단위로 저장된 기존 키를 유지하면서, 같은 초 안의 서로 다른 기한도 구분한다.
		String epoch = earliest.getEpochSecond() + (earliest.getNano() == 0 ? "" : ":" + earliest.getNano());
		boolean includesBid = candidate.deadlines().stream().anyMatch(NotificationEmailTemplates.DeadlineLine::bidDeadline);
		String dedupKey = "deadline:" + candidate.userId() + ":" + candidate.trackedNoticeId() + ":"
				+ candidate.revisionKey() + ":" + epoch;
		if (notificationRepository.existsByDedupKey(dedupKey)) {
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
		RenderedEmail rendered = render(candidate);
		emailOutboxService.enqueue(EmailOutboxRequest.of(candidate.userId(), candidate.trackedNoticeId(),
				notification.getId(), NotificationType.DEADLINE_APPROACHING.name(), "email:" + dedupKey,
				rendered, earliest), now);
		return true;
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

	private static String statusLabel(ReviewItem.Status status, ReviewStatus reviewStatus) {
		if (status == null) {
			return switch (reviewStatus) {
				case QUEUED -> "검토 대기";
				case RUNNING -> "검토 중";
				case FAILED -> "검토 실패";
				default -> "검토 전";
			};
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
		return instant == null ? null : instant.truncatedTo(ChronoUnit.MICROS);
	}

	public record Decision(Long trackedNoticeId, Long noticeVersionId, String reason, List<Instant> dueAts,
			int unsubmittedCount, int actionRequiredCount, ReviewStatus reviewStatus, boolean created) {
	}

	private record Upcoming(NoticeVersion version, Checklist checklist, List<SubmissionUnit> units,
			TreeMap<Instant, List<ChecklistItem>> dueItems, String revisionKey) {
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
			boolean submissionUnknown,
			ReviewStatus reviewStatus
	) {
		boolean needsReminder() {
			return submissionUnknown || !unsubmittedUnits.isEmpty() || actionRequiredCount > 0;
		}

		Decision decision(String reason, boolean created) {
			List<Instant> dueAts = deadlines.stream().map(NotificationEmailTemplates.DeadlineLine::dueAt).toList();
			return new Decision(trackedNoticeId, noticeVersionId, reason, dueAts, unsubmittedUnits.size(),
					actionRequiredCount, reviewStatus, created);
		}
	}
}
