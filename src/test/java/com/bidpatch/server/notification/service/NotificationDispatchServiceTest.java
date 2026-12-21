package com.bidpatch.server.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.mail.WebLinks;
import com.bidpatch.server.mail.outbox.EmailOutboxRequest;
import com.bidpatch.server.mail.outbox.EmailOutboxService;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationTargetTab;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.dto.ReviewStatus;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.service.CurrentReviewLookup;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class NotificationDispatchServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-18T06:00:00Z");

	private final NotificationRepository notificationRepository = mock(NotificationRepository.class);
	private final TrackedNoticeRepository trackedNoticeRepository = mock(TrackedNoticeRepository.class);
	private final ReviewItemRepository reviewItemRepository = mock(ReviewItemRepository.class);
	private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
	private final ChecklistItemRepository checklistItemRepository = mock(ChecklistItemRepository.class);
	private final NoticeChangeRepository noticeChangeRepository = mock(NoticeChangeRepository.class);
	private final EmailOutboxService emailOutboxService = mock(EmailOutboxService.class);
	private final WebLinks webLinks = new WebLinks("https://app.bidpatch.test", new MockEnvironment());

	private final ChecklistRepository checklists = mock(ChecklistRepository.class);
	private final NoticeVersionRepository versions = mock(NoticeVersionRepository.class);
	private final CurrentReviewLookup lookup = mock(CurrentReviewLookup.class);
	private NotificationDispatchService service;

	@BeforeEach
	void setUp() {
		when(txManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
		when(notificationRepository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
		AutoReviewEmailService drafts = new AutoReviewEmailService(trackedNoticeRepository, versions,
				checklists, lookup, reviewItemRepository, checklistItemRepository, webLinks, Optional.empty());
		service = new NotificationDispatchService(notificationRepository, trackedNoticeRepository, reviewItemRepository,
				drafts, noticeChangeRepository, emailOutboxService, webLinks, txManager);
	}

	@Test
	void notifiesActiveTrackersOnRevisionReadyAndMarksAutoReviewForUsersWithDocs() {
		TrackedNotice tracker1 = tracked(101L, 10L, 1L, null);
		TrackedNotice tracker2 = tracked(102L, 20L, 1L, null);
		when(trackedNoticeRepository.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(1L))
				.thenReturn(List.of(tracker1, tracker2));

		service.notifyRevisionReady(1L, 52L, 701L, "001", "네트워크 유지관리", 2, 30, Set.of(101L), NOW);

		ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
		verify(notificationRepository, times(2)).saveAndFlush(captor.capture());
		List<Notification> saved = captor.getAllValues();
		assertThat(saved.get(0).getUserId()).isEqualTo(10L);
		assertThat(saved.get(0).getType()).isEqualTo(NotificationType.REVISION_READY);
		assertThat(saved.get(0).getTitle()).isEqualTo("정정공고(001)가 반영되었습니다");
		assertThat(saved.get(0).getBody()).contains("기존 서류 자동 재검토 시작");
		assertThat(saved.get(0).getTargetTab()).isEqualTo(NotificationTargetTab.CHANGES);
		assertThat(saved.get(0).getChangeId()).isEqualTo(701L);
		assertThat(saved.get(0).getDedupKey()).isEqualTo("revision-ready:10:701");

		assertThat(saved.get(1).getUserId()).isEqualTo(20L);
		assertThat(saved.get(1).getBody()).doesNotContain("기존 서류 자동 재검토 시작");
		assertThat(saved.get(1).getDedupKey()).isEqualTo("revision-ready:20:701");
	}

	@Test
	void distinguishesAutoRevisionActionRequiredFromManualAndCleanAutoReview() {
		TrackedNotice tracker = tracked(101L, 10L, 1L, null);
		when(trackedNoticeRepository.findById(101L)).thenReturn(Optional.of(tracker));

		Review review = Review.queued(101L, 501L, "h".repeat(64), Review.TriggerSource.AUTO_REVISION, NOW);
		ReviewItem needsUpdate = new ReviewItem(review, 1L, ReviewItem.Status.NEEDS_UPDATE, "부족", "보완", List.of(), List.of());
		ReviewItem satisfied = new ReviewItem(review, 2L, ReviewItem.Status.SATISFIED, "충족", null, List.of(), List.of());
		when(reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(901L))
				.thenReturn(List.of(needsUpdate, satisfied));
		when(reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(902L))
				.thenReturn(List.of(satisfied));
		when(reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(903L))
				.thenReturn(List.of(needsUpdate));

		service.notifyReviewReady(101L, 52L, 901L, Review.TriggerSource.AUTO_REVISION, "네트워크 유지관리", NOW);
		service.notifyReviewReady(101L, 52L, 902L, Review.TriggerSource.AUTO_REVISION, "네트워크 유지관리", NOW);
		service.notifyReviewReady(101L, 52L, 903L, Review.TriggerSource.MANUAL, "네트워크 유지관리", NOW);

		ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
		verify(notificationRepository, times(3)).saveAndFlush(captor.capture());
		List<Notification> saved = captor.getAllValues();

		assertThat(saved.get(0).getType()).isEqualTo(NotificationType.AUTO_REVIEW_ACTION_REQUIRED);
		assertThat(saved.get(0).getTitle()).isEqualTo("정정 후 서류 보완이 필요합니다");
		assertThat(saved.get(0).getBody()).contains("보완 필요 1건 · 충족 1건");

		assertThat(saved.get(1).getType()).isEqualTo(NotificationType.AUTO_REVIEW_READY);
		assertThat(saved.get(1).getTitle()).isEqualTo("정정 후 서류 자동 재검토가 완료되었습니다");

		assertThat(saved.get(2).getType()).isEqualTo(NotificationType.REVIEW_READY);
		assertThat(saved.get(2).getTitle()).isEqualTo("서류 검토가 완료되었습니다");
	}

	@Test
	void skipsUntrackedNoticeAndSwallowsDuplicateOrStorageErrors() {
		TrackedNotice untracked = tracked(101L, 10L, 1L, NOW.minusSeconds(60));
		when(trackedNoticeRepository.findById(101L)).thenReturn(Optional.of(untracked));

		service.notifyReviewReady(101L, 52L, 901L, Review.TriggerSource.MANUAL, "공고", NOW);
		verify(notificationRepository, never()).saveAndFlush(any());

		TrackedNotice active = tracked(102L, 20L, 1L, null);
		when(trackedNoticeRepository.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(1L)).thenReturn(List.of(active));
		when(notificationRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("dup"));

		service.notifyChecklistReady(1L, 51L, 601L, "공고", 12, NOW);
		verify(notificationRepository).saveAndFlush(any());
	}

	@Test
	void queuesRevisionMailPerTrackerAndActionRequiredMailOnlyForAutoReviewGaps() {
		TrackedNotice tracker1 = tracked(101L, 10L, 1L, null);
		TrackedNotice tracker2 = tracked(102L, 20L, 1L, null);
		when(trackedNoticeRepository.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(1L))
				.thenReturn(List.of(tracker1, tracker2));
		when(trackedNoticeRepository.findById(101L)).thenReturn(Optional.of(tracker1));

		service.notifyRevisionReady(1L, 52L, 701L, "001", "네트워크 유지관리", 2, 30, Set.of(101L), NOW);

		ArgumentCaptor<EmailOutboxRequest> requests = ArgumentCaptor.forClass(EmailOutboxRequest.class);
		verify(emailOutboxService, times(2)).enqueue(requests.capture(), any());
		EmailOutboxRequest first = requests.getAllValues().get(0);
		assertThat(first.userId()).isEqualTo(10L);
		assertThat(first.trackedNoticeId()).isEqualTo(101L);
		assertThat(first.templateCode()).isEqualTo("REVISION_READY");
		assertThat(first.dedupKey()).isEqualTo("email:revision-ready:10:701");
		assertThat(first.subject()).isEqualTo("[BidPatch] 정정공고(001) 반영 · 네트워크 유지관리");
		assertThat(first.textBody()).contains("다시 검토하고 있어요", "https://app.bidpatch.test/#/detail?id=101&tab=changes");
		assertThat(first.textBody()).contains("메일로 알려드릴게요").doesNotContain("초안", "승인");
		assertThat(first.htmlBody()).contains("메일로 알려드릴게요").doesNotContain("초안", "승인");
		assertThat(requests.getAllValues().get(1).textBody()).doesNotContain("다시 검토하고 있어요");

		Review review = Review.queued(101L, 501L, "h".repeat(64), Review.TriggerSource.AUTO_REVISION, NOW);
		ReflectionTestUtils.setField(review, "id", 901L);
		review.markReady(NOW);
		NoticeVersion version = mock(NoticeVersion.class);
		when(version.getId()).thenReturn(52L);
		when(version.getTitle()).thenReturn("네트워크 유지관리");
		Notice notice = mock(Notice.class);
		when(version.getNotice()).thenReturn(notice);
		when(version.getBidDeadlineAt()).thenReturn(NOW.plusSeconds(3600));
		when(versions.findFirstByNotice_IdOrderByVersionNumberDesc(1L)).thenReturn(Optional.of(version));
		Checklist checklist = Checklist.queued(version, NOW);
		checklist.markReady(List.of(), NOW);
		when(checklists.findByNoticeVersion_Id(52L)).thenReturn(Optional.of(checklist));
		when(lookup.find(101L, checklist)).thenReturn(new CurrentReviewLookup.Match(ReviewStatus.READY, review));
		ReviewItem missing = new ReviewItem(review, 7L, ReviewItem.Status.MISSING, "없음", "서약서 제출", List.of(), List.of());
		ReviewItem satisfied = new ReviewItem(review, 8L, ReviewItem.Status.SATISFIED, "충족", null, List.of(), List.of());
		when(reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(901L)).thenReturn(List.of(missing, satisfied));
		when(reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(902L)).thenReturn(List.of(satisfied));
		when(reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(903L)).thenReturn(List.of(missing));

		service.notifyReviewReady(101L, 52L, 901L, Review.TriggerSource.AUTO_REVISION, "네트워크 유지관리", NOW);
		service.notifyReviewReady(101L, 52L, 902L, Review.TriggerSource.AUTO_REVISION, "네트워크 유지관리", NOW);
		service.notifyReviewReady(101L, 52L, 903L, Review.TriggerSource.MANUAL, "네트워크 유지관리", NOW);

		verify(emailOutboxService, times(3)).enqueue(requests.capture(), any());
		EmailOutboxRequest action = requests.getAllValues().get(requests.getAllValues().size() - 1);
		assertThat(action.expiresAt()).isEqualTo(NOW.plusSeconds(3600));
		assertThat(action.templateCode()).isEqualTo("AUTO_REVIEW_ACTION_REQUIRED_V2");
		assertThat(action.dedupKey()).isEqualTo("email:review-ready:10:901");
		assertThat(action.textBody()).contains("[미확인] 제출 요건", "다음 조치: 서약서 제출", "&tab=checklist");
	}

	@Test
	void keepsInAppNotificationWhenQueueingMailFails() {
		TrackedNotice tracker = tracked(101L, 10L, 1L, null);
		when(trackedNoticeRepository.findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(1L)).thenReturn(List.of(tracker));
		when(notificationRepository.saveAndFlush(any())).thenAnswer(invocation -> {
			Notification notification = invocation.getArgument(0);
			assertThat(notification.getId()).isNull();
			ReflectionTestUtils.setField(notification, "id", 501L);
			return notification;
		});
		when(emailOutboxService.enqueue(any(), any())).thenThrow(new IllegalStateException("outbox down"));

		service.notifyRevisionReady(1L, 52L, 701L, "001", "공고", 1, 1, Set.of(), NOW);

		verify(notificationRepository, times(2)).saveAndFlush(any());
		verify(emailOutboxService, times(1)).enqueue(any(), any());
	}

	private static TrackedNotice tracked(Long id, Long userId, Long noticeId, Instant untrackedAt) {
		TrackedNotice notice = new TrackedNotice(userId, noticeId, NOW.minusSeconds(300), untrackedAt);
		ReflectionTestUtils.setField(notice, "id", id);
		return notice;
	}
}
