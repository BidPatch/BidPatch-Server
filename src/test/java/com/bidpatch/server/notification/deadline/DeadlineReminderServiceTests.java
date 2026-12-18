package com.bidpatch.server.notification.deadline;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.mail.WebLinks;
import com.bidpatch.server.mail.outbox.EmailOutboxService;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import com.bidpatch.server.submission.completion.repository.SubmissionMarkRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"bidpatch.analysis.poll-delay-ms=600000",
		"bidpatch.revision-monitor.enabled=false",
		"bidpatch.deadline-reminder.enabled=false",
		"bidpatch.mail.outbox.enabled=false",
		"bidpatch.web.base-url=https://app.bidpatch.test"
})
class DeadlineReminderServiceTests {

	private static final Instant T0 = Instant.parse("2026-12-18T01:10:00Z");

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@DynamicPropertySource
	static void redisProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
	}

	@Autowired TrackedNoticeRepository trackedNoticeRepository;
	@Autowired NoticeRepository noticeRepository;
	@Autowired NoticeVersionRepository noticeVersionRepository;
	@Autowired ChecklistRepository checklistRepository;
	@Autowired ChecklistItemRepository checklistItemRepository;
	@Autowired SubmissionMarkRepository submissionMarkRepository;
	@Autowired ReviewRepository reviewRepository;
	@Autowired ReviewItemRepository reviewItemRepository;
	@Autowired DeadlineReminderRepository deadlineReminderRepository;
	@Autowired NotificationRepository notificationRepository;
	@Autowired EmailOutboxService emailOutboxService;
	@Autowired WebLinks webLinks;
	@Autowired PlatformTransactionManager transactionManager;
	@Autowired TransactionTemplate transactionTemplate;
	@Autowired UserRepository userRepository;
	@Autowired JdbcTemplate jdbc;

	private final List<Long> userIds = new ArrayList<>();
	private final List<Long> noticeIds = new ArrayList<>();

	@AfterEach
	void cleanup() {
		for (Long userId : userIds) {
			jdbc.update("delete from email_outbox where user_id = ?", userId);
			jdbc.update("delete from deadline_reminders where tracked_notice_id in "
					+ "(select id from tracked_notices where user_id = ?)", userId);
			jdbc.update("delete from notifications where user_id = ?", userId);
			jdbc.update("delete from submission_marks where tracked_notice_id in "
					+ "(select id from tracked_notices where user_id = ?)", userId);
			jdbc.update("delete from review_items where review_id in (select r.id from reviews r "
					+ "join tracked_notices t on t.id = r.tracked_notice_id where t.user_id = ?)", userId);
			jdbc.update("delete from reviews where tracked_notice_id in "
					+ "(select id from tracked_notices where user_id = ?)", userId);
			jdbc.update("delete from tracked_notices where user_id = ?", userId);
		}
		for (Long noticeId : noticeIds) {
			jdbc.update("delete from checklist_items where checklist_id in (select c.id from checklists c "
					+ "join notice_versions v on v.id = c.notice_version_id where v.notice_id = ?)", noticeId);
			jdbc.update("delete from checklists where notice_version_id in "
					+ "(select id from notice_versions where notice_id = ?)", noticeId);
			jdbc.update("delete from notice_versions where notice_id = ?", noticeId);
			jdbc.update("delete from notices where id = ?", noticeId);
		}
		for (Long userId : userIds) {
			jdbc.update("delete from users where id = ?", userId);
		}
	}

	@Test
	void bundlesDueTimesPerTrackerSkipsFullySubmittedAndNeverRepeats() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		User pending = user("미제출", suffix);
		User submitted = user("제출 완료", suffix);
		User gaps = user("보완 필요", suffix);

		Notice notice = notice(suffix);
		NoticeVersion version = version(notice, T0.plus(Duration.ofHours(20)));
		Checklist checklist = checklistRepository.saveAndFlush(Checklist.queued(version, T0));
		ChecklistItem proposal = checklistItemRepository.saveAndFlush(new ChecklistItem(checklist, null, 1,
				"제안서 제출", "필수", List.of("제안서", "요약서"), "PDF", T0.plus(Duration.ofHours(10)), "전자우편", List.of()));
		ChecklistItem presentation = checklistItemRepository.saveAndFlush(new ChecklistItem(checklist, null, 2,
				"발표 자료", "필수", List.of("발표 자료"), null, T0.plus(Duration.ofHours(30)), "현장 제출", List.of()));
		checklistItemRepository.saveAndFlush(new ChecklistItem(checklist, null, 3,
				"기한 없음", "필수", List.of(), null, null, null, List.of()));
		transactionTemplate.executeWithoutResult(status -> checklistRepository.findById(checklist.getId())
				.orElseThrow().markReady(List.of(
						new SubmissionUnit(UnitCode.PRICE_BID, "가격 입찰", "필수", List.of()),
						new SubmissionUnit(UnitCode.PROPOSAL, "제안서", "필수", List.of())), T0));

		TrackedNotice pendingTracked = track(pending, notice);
		TrackedNotice submittedTracked = track(submitted, notice);
		TrackedNotice gapsTracked = track(gaps, notice);
		for (TrackedNotice tracked : List.of(submittedTracked, gapsTracked)) {
			for (String unit : List.of("PRICE_BID", "PROPOSAL")) {
				submissionMarkRepository.saveAndFlush(new SubmissionMark(
						new SubmissionMarkId(tracked.getId(), "001", unit), T0.minusSeconds(60)));
			}
		}
		Review review = reviewRepository.saveAndFlush(Review.queued(
				gapsTracked.getId(), checklist.getId(), "c".repeat(64), Review.TriggerSource.MANUAL, T0));
		reviewItemRepository.saveAndFlush(new ReviewItem(review, proposal.getId(), ReviewItem.Status.MISSING,
				"없음", "제출", List.of(), List.of()));
		transactionTemplate.executeWithoutResult(status ->
				reviewRepository.findById(review.getId()).orElseThrow().markReady(T0));

		assertThat(service(T0).remindDue()).isEqualTo(2);

		Map<String, Object> first = jdbc.queryForMap(
				"select subject, text_body, expires_at, template_code from email_outbox where user_id = ?",
				pending.getId());
		assertThat(first.get("template_code")).isEqualTo("DEADLINE_APPROACHING");
		assertThat((String) first.get("subject")).isEqualTo("[BidPatch] 입찰 마감 D-1 · 클라우드 운영 용역");
		assertThat((String) first.get("text_body")).contains(
				"12월 18일(금) 20:10 제출 기한", "제안서 제출 [검토 전] · 제출 방법: 전자우편 · 필요 서류: 제안서, 요약서",
				"12월 19일(토) 06:10 입찰 마감", "아직 제출 완료로 표시하지 않은 제출 단위: 가격 입찰, 제안서",
				"https://app.bidpatch.test/#/detail?id=" + pendingTracked.getId() + "&tab=submission")
				.doesNotContain("발표 자료").doesNotContain("기한 없음");
		assertThat(first.get("expires_at")).isEqualTo(LocalDateTime.ofInstant(T0.plus(Duration.ofHours(10)), ZoneOffset.UTC));
		assertThat((String) jdbc.queryForObject("select text_body from email_outbox where user_id = ?",
				String.class, gaps.getId())).contains("제안서 제출 [미확인]", "보완 필요·미확인 항목 1건");
		assertThat(count("select count(*) from notifications where user_id = ?", submitted.getId())).isZero();
		assertThat(jdbc.queryForObject(
				"select concat(type, '|', target_tab, '|', title) from notifications where user_id = ?",
				String.class, pending.getId()))
				.isEqualTo("DEADLINE_APPROACHING|SUBMISSION|입찰 마감이 24시간 안으로 다가왔습니다");
		assertThat(count("select count(*) from deadline_reminders where tracked_notice_id = ?",
				pendingTracked.getId())).isEqualTo(2);

		assertThat(service(T0.plus(Duration.ofHours(1))).remindDue()).isZero();

		assertThat(service(T0.plus(Duration.ofHours(7))).remindDue()).isEqualTo(2);
		List<String> subjects = jdbc.queryForList(
				"select subject from email_outbox where user_id = ? order by id", String.class, pending.getId());
		assertThat(subjects).containsExactly("[BidPatch] 입찰 마감 D-1 · 클라우드 운영 용역",
				"[BidPatch] 제출 기한 D-1 (발표 자료) · 클라우드 운영 용역");
		assertThat(count("select count(*) from notifications where user_id = ?", submitted.getId())).isZero();
		assertThat(presentation.getId()).isNotNull();
	}

	@Test
	void remindsEveryTrackerWhenSubmissionStatusIsUnknownAndIgnoresPastOrUntracked() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		User active = user("추적", suffix);
		User left = user("해제", suffix);
		Notice notice = notice(suffix);
		version(notice, T0.plus(Duration.ofHours(3)));
		track(active, notice);
		trackedNoticeRepository.saveAndFlush(new TrackedNotice(left.getId(), notice.getId(), T0, T0.plusSeconds(1)));

		Notice past = notice(suffix + "p");
		version(past, T0.minusSeconds(60));
		User pastUser = user("지난 공고", suffix);
		track(pastUser, past);

		assertThat(service(T0).remindDue()).isEqualTo(1);
		assertThat(jdbc.queryForObject("select text_body from email_outbox where user_id = ?", String.class,
				active.getId())).contains("제출 여부를 아직 확인할 수 없어요");
		assertThat(count("select count(*) from notifications where user_id in (?, ?)",
				left.getId(), pastUser.getId())).isZero();
	}

	private DeadlineReminderService service(Instant now) {
		return new DeadlineReminderService(trackedNoticeRepository, noticeVersionRepository, checklistRepository,
				checklistItemRepository, submissionMarkRepository, reviewRepository, reviewItemRepository,
				deadlineReminderRepository, notificationRepository, emailOutboxService, webLinks, transactionManager,
				true, Clock.fixed(now, ZoneOffset.UTC));
	}

	private User user(String name, String suffix) {
		User user = userRepository.saveAndFlush(new User(name,
				"deadline-" + UUID.randomUUID().toString().substring(0, 8) + "-" + suffix + "@bidpatch.test",
				"test-hash", T0.minus(Duration.ofDays(1))));
		userIds.add(user.getId());
		return user;
	}

	private Notice notice(String suffix) {
		Notice notice = noticeRepository.saveAndFlush(new Notice("R26BK-DL-" + suffix,
				Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE, T0, Notice.CollectionStatus.READY, null, T0));
		noticeIds.add(notice.getId());
		return notice;
	}

	private NoticeVersion version(Notice notice, Instant bidDeadline) {
		return noticeVersionRepository.saveAndFlush(new NoticeVersion(notice, 1, "001", "정정공고", "클라우드 운영 용역",
				"조달청", "행정안전부", T0.minus(Duration.ofDays(3)), bidDeadline,
				"https://www.g2b.go.kr/v1", "g2b/v1.pdf", "a".repeat(64), "b".repeat(64), T0));
	}

	private TrackedNotice track(User user, Notice notice) {
		return trackedNoticeRepository.saveAndFlush(new TrackedNotice(user.getId(), notice.getId(), T0, null));
	}

	private int count(String sql, Object... args) {
		Integer value = jdbc.queryForObject(sql, Integer.class, args);
		return value == null ? 0 : value;
	}
}
