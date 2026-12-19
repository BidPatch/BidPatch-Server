package com.bidpatch.server.notification.deadline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.bidpatch.server.cp9.Cp9Containers;
import com.bidpatch.server.cp9.Cp9Report;
import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.WebLinks;
import com.bidpatch.server.mail.exception.EmailDeliveryException;
import com.bidpatch.server.mail.outbox.EmailOutboxService;
import com.bidpatch.server.mail.outbox.EmailOutboxWorker;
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
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import com.bidpatch.server.submission.completion.repository.SubmissionMarkRepository;
import com.bidpatch.server.submission.completion.service.SubmissionStatusService;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.dto.ReviewResultsResponse;
import com.bidpatch.server.submission.review.dto.ReviewStatus;
import com.bidpatch.server.submission.review.repository.ReviewDocumentRepository;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.submission.review.service.CurrentReviewLookup;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
import com.bidpatch.server.submission.review.service.ReviewService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("cp9")
@SpringBootTest(properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"bidpatch.analysis.poll-delay-ms=600000",
		"bidpatch.revision-monitor.enabled=false",
		"bidpatch.deadline-reminder.enabled=false",
		"bidpatch.mail.outbox.enabled=false",
		"bidpatch.web.base-url=https://app.bidpatch.test"
})
class DeadlineReminderServiceTests extends Cp9Containers {

	private static final Instant T0 = Instant.parse("2026-12-18T01:10:00Z");

	@Autowired TrackedNoticeRepository trackedNoticeRepository;
	@Autowired NoticeRepository noticeRepository;
	@Autowired NoticeVersionRepository noticeVersionRepository;
	@Autowired ChecklistRepository checklistRepository;
	@Autowired ChecklistItemRepository checklistItemRepository;
	@Autowired SubmissionMarkRepository submissionMarkRepository;
	@Autowired ReviewRepository reviewRepository;
	@Autowired ReviewDocumentRepository reviewDocumentRepository;
	@Autowired ReviewItemRepository reviewItemRepository;
	@Autowired DeadlineReminderRepository deadlineReminderRepository;
	@Autowired NotificationRepository notificationRepository;
	@Autowired EmailOutboxService emailOutboxService;
	@Autowired WebLinks webLinks;
	@Autowired PlatformTransactionManager transactionManager;
	@Autowired TransactionTemplate transactionTemplate;
	@Autowired UserRepository userRepository;
	@Autowired JdbcTemplate jdbc;
	@Autowired ReviewService reviewService;
	@Autowired SubmissionStatusService submissionStatusService;
	@Autowired CurrentReviewLookup currentReviewLookup;
	@Autowired DocumentRepository documentRepository;
	@Autowired EmailOutboxWorker worker;
	@MockitoBean EmailSender sender;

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
			jdbc.update("delete from review_documents where review_id in (select r.id from reviews r "
					+ "join tracked_notices t on t.id = r.tracked_notice_id where t.user_id = ?)", userId);
			jdbc.update("delete from reviews where tracked_notice_id in "
					+ "(select id from tracked_notices where user_id = ?)", userId);
			jdbc.update("delete from documents where tracked_notice_id in "
					+ "(select id from tracked_notices where user_id = ?) order by id desc", userId);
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
				gapsTracked.getId(), checklist.getId(), ReviewAnalysisService.documentSetHash(
						List.of(upload(gapsTracked, null))), Review.TriggerSource.MANUAL, T0));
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

	@Test
	void replacementDoesNotCarryForwardAnOldFinding() {
		Scenario scenario = scenario(T0, true, ReviewItem.Status.MISSING);
		upload(scenario.tracked(), scenario.document());
		check("REPLACED", scenario, "REPLACE_DOCUMENT", "SUBMITTED_NO_CURRENT_REVIEW", 0, 0, 0,
				ReviewStatus.NOT_REQUESTED);
	}

	@Test
	void historyChangesReminderForIndependentUsersAndRepeatsAreDistinct() {
		Scenario a = scenario(T0, false, ReviewItem.Status.SATISFIED);
		check("A", a, "NOT_MARKED", "UNSUBMITTED", 1, 1, 0, ReviewStatus.READY);
		check("E", a, "REPEAT_A", "ALREADY_REMINDED", 0, 1, 0, ReviewStatus.READY);
		Scenario b = variant(a, true, ReviewItem.Status.SATISFIED);
		check("B", b, "MARKED", "SUBMITTED_NO_ACTION", 0, 0, 0, ReviewStatus.READY);
		Scenario c = variant(a, true, ReviewItem.Status.NEEDS_UPDATE);
		check("C", c, "MARKED_WITH_GAP", "ACTION_REQUIRED", 1, 0, 1, ReviewStatus.READY);
		Scenario d = variant(a, false, ReviewItem.Status.SATISFIED);
		submissionMarkRepository.saveAndFlush(new SubmissionMark(
				new SubmissionMarkId(d.tracked().getId(), "000", "PROPOSAL"), T0.minusSeconds(100)));
		check("D", d, "PREVIOUS_REVISION_ONLY", "UNSUBMITTED", 1, 1, 0, ReviewStatus.READY);
	}

	/** 같은 V2·제출 단위·기한과 같은 내용의 문서로, 기한 이력이 섞이지 않는 계정별 실험을 만든다. */
	private Scenario variant(Scenario baseline, boolean submitted, ReviewItem.Status result) {
		Notice notice = noticeRepository.findById(baseline.tracked().getNoticeId()).orElseThrow();
		TrackedNotice tracked = track(user("담당자", "history"), notice);
		if (submitted) {
			mark(tracked);
		}
		Scenario other = new Scenario(tracked, upload(tracked, null), baseline.item());
		ready(other, result);
		return other;
	}

	private void check(String variant, Scenario scenario, String input, String reason, int created,
			int unsubmitted, int gaps, ReviewStatus status) {
		Long id = scenario.tracked().getId();
		int before = count("select count(*) from notifications where tracked_notice_id = ?", id);
		int beforeMail = count("select count(*) from email_outbox where tracked_notice_id = ?", id);
		int beforeDue = count("select count(*) from deadline_reminders where tracked_notice_id = ?", id);
		List<DeadlineReminderService.Decision> decisions = new ArrayList<>();
		service(T0).remindDue(decisions::add);
		DeadlineReminderService.Decision decision = decisions.stream()
				.filter(value -> id.equals(value.trackedNoticeId())).findFirst().orElse(null);
		Long owner = scenario.tracked().getUserId();
		ReviewResultsResponse screen = reviewService.getReviewResults(owner, id, null, null, null, null);
		Map<String, Object> expected = new LinkedHashMap<>();
		expected.put("reason", reason);
		expected.put("notifications", created);
		expected.put("mailRows", created);
		expected.put("senderCalls", 0L);
		expected.put("unsubmitted", unsubmitted);
		expected.put("markedSubmitted", unsubmitted == 0);
		expected.put("gaps", gaps);
		expected.put("review", status.name());
		expected.put("screen", status.name());
		expected.put("matchingDocuments", true);
		expected.put("priorDeadlines", variant.equals("E") ? 1 : 0);
		expected.put("created", created == 1);
		expected.put("due", List.of(T0.plus(Duration.ofHours(20)).toString()));
		Map<String, Object> observed = new LinkedHashMap<>();
		observed.put("notifications", count("select count(*) from notifications where tracked_notice_id = ?", id) - before);
		observed.put("mailRows", count("select count(*) from email_outbox where tracked_notice_id = ?", id) - beforeMail);
		observed.put("senderCalls", mockingDetails(sender).getInvocations().stream()
				.filter(call -> call.getMethod().getName().equals("send")).count());
		observed.put("markedSubmitted", submissionStatusService.getSubmissionStatuses(owner, id, null).items()
				.stream().findFirst().map(unit -> unit.markedSubmitted()).orElse(null));
		observed.put("priorDeadlines", beforeDue);
		observed.put("screen", screen.status().name());
		List<String> activeIds = documentRepository.findCurrentDocumentsOrderByIdAsc(id).stream()
				.map(document -> document.getId().toString()).toList();
		observed.put("matchingDocuments", screen.result() == null ? screen.status() != ReviewStatus.READY
				: screen.result().documentIds().equals(activeIds));
		if (decision != null) {
			observed.put("reason", decision.reason());
			observed.put("unsubmitted", decision.unsubmittedCount());
			observed.put("gaps", decision.actionRequiredCount());
			observed.put("review", decision.reviewStatus().name());
			observed.put("created", decision.created());
			observed.put("due", decision.dueAts().stream().map(Instant::toString).toList());
		}
		Cp9Report.record("S07", variant, "U" + (variant.equals("E") ? "A" : variant),
				"V2", "001", input, decision == null ? null : decision.reason(), expected, observed);
		assertThat(observed).isEqualTo(expected);
		verify(sender, never()).send(any());
	}

	@Test
	void submissionAfterEnqueueSuppressesDelivery() {
		Instant now = Instant.now().minusSeconds(5);
		Scenario scenario = scenario(now, false, ReviewItem.Status.SATISFIED);
		assertThat(service(now).remindDue()).isOne();
		submissionStatusService.updateSubmissionStatus(scenario.tracked().getUserId(), scenario.tracked().getId(),
				"PROPOSAL", scenario.item().getChecklist().getNoticeVersion().getId().toString(), true, true);
		assertThat(worker.processBatch()).isOne();
		verify(sender, never()).send(any());
		assertThat(jdbc.queryForObject("select status from email_outbox where user_id = ?",
				String.class, scenario.tracked().getUserId())).isEqualTo("SKIPPED");
	}

	@Test
	void replacementWithoutReadyReviewOrAfterRemovalNeverUsesStaleResults() {
		Scenario scenario = scenario(T0, true, ReviewItem.Status.MISSING);
		Document replacement = upload(scenario.tracked(), scenario.document());
		Long id = scenario.tracked().getId();
		Review review = Review.queued(id, scenario.item().getChecklist().getId(),
				ReviewAnalysisService.documentSetHash(List.of(replacement)), T0);
		reviewRepository.saveAndFlush(review);
		assertStatus(scenario, ReviewStatus.QUEUED);
		review.markRunning(T0);
		reviewRepository.saveAndFlush(review);
		assertStatus(scenario, ReviewStatus.RUNNING);
		review.markFailed(new FailureDetails("FAILED", "시험", true), T0);
		reviewRepository.saveAndFlush(review);
		assertStatus(scenario, ReviewStatus.FAILED);
		replacement.softDelete(T0);
		documentRepository.saveAndFlush(replacement);
		assertStatus(scenario, ReviewStatus.NO_UPLOADS);
	}

	private void assertStatus(Scenario scenario, ReviewStatus status) {
		List<DeadlineReminderService.Decision> decisions = new ArrayList<>();
		assertThat(service(T0).remindDue(decisions::add)).isZero();
		assertThat(decisions).singleElement().satisfies(decision -> {
			assertThat(decision.reviewStatus()).isEqualTo(status);
			assertThat(decision.actionRequiredCount()).isZero();
		});
		assertThat(reviewService.getReviewResults(scenario.tracked().getUserId(), scenario.tracked().getId(), null,
				null, null, null).status()).isEqualTo(status);
	}

	@Test
	void restoresExactPreviouslyReviewedSetWhenAddedFileIsRemoved() {
		Scenario scenario = scenario(T0, true, ReviewItem.Status.MISSING);
		Document extra = upload(scenario.tracked(), null);
		ready(scenario, ReviewItem.Status.SATISFIED);
		assertStatus(scenario, ReviewStatus.READY);
		extra.softDelete(T0);
		documentRepository.saveAndFlush(extra);
		assertThat(service(T0).remindDue()).isOne();
		assertThat(jdbc.queryForObject("select text_body from email_outbox where tracked_notice_id = ?",
				String.class, scenario.tracked().getId())).contains("제안서 제출 [미확인]");
	}

	@Test
	void rechecksAfterTemporarySendFailureAndSkipsResolvedCorrection() {
		Instant now = Instant.now().minusSeconds(5);
		Scenario scenario = scenario(now, true, ReviewItem.Status.MISSING);
		assertThat(service(now).remindDue()).isOne();
		doThrow(new EmailDeliveryException("test", new IllegalStateException())).when(sender).send(any());
		assertThat(worker.processBatch()).isOne();
		upload(scenario.tracked(), scenario.document());
		ready(scenario, ReviewItem.Status.SATISFIED);
		jdbc.update("update email_outbox set next_attempt_at = created_at where tracked_notice_id = ?",
				scenario.tracked().getId());
		assertThat(worker.processBatch()).isOne();
		verify(sender, times(1)).send(any());
		assertThat(jdbc.queryForObject("select last_error from email_outbox where tracked_notice_id = ?",
				String.class, scenario.tracked().getId())).isEqualTo("DEADLINE_NO_LONGER_APPLICABLE");
	}

	@Test
	void keepsUnsubmittedReasonButRerendersCurrentReviewJustBeforeDelivery() {
		Instant now = Instant.now().minusSeconds(5);
		Scenario scenario = scenario(now, false, ReviewItem.Status.MISSING);
		assertThat(service(now).remindDue()).isOne();
		upload(scenario.tracked(), scenario.document());
		ready(scenario, ReviewItem.Status.NEEDS_UPDATE);
		assertThat(worker.processBatch()).isOne();
		ArgumentCaptor<EmailMessage> mail = ArgumentCaptor.forClass(EmailMessage.class);
		verify(sender).send(mail.capture());
		assertThat(mail.getValue().textBody()).contains("제안서 제출 [보완 필요]", "표시하지 않은 제출 단위")
				.doesNotContain("제안서 제출 [미확인]");
	}

	@Test
	void windowIsOpenAtNowClosedAtTwentyFourHours() {
		Instant upper = T0.plus(Duration.ofHours(24));
		for (Instant deadline : List.of(T0, upper, upper.plusNanos(1000))) {
			String suffix = UUID.randomUUID().toString().substring(0, 8);
			Notice notice = notice(suffix);
			version(notice, deadline);
			track(user("기한", suffix), notice);
		}
		assertThat(service(T0).remindDue()).isOne();
		assertThat(service(T0).remindDue()).isZero();
		assertThat(service(T0.plusSeconds(1)).remindDue()).isOne();
	}

	private record Scenario(TrackedNotice tracked, Document document, ChecklistItem item) {
	}

	private Scenario scenario(Instant now, boolean submitted, ReviewItem.Status result) {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		Notice notice = notice(suffix);
		Instant deadline = now.plus(Duration.ofHours(20));
		noticeVersionRepository.saveAndFlush(new NoticeVersion(notice, 1, "000", "일반공고", "클라우드 운영 용역",
				"조달청", "행정안전부", now.minus(Duration.ofDays(4)), deadline,
				"https://www.g2b.go.kr/v0", "g2b/v0.pdf", "c".repeat(64), "d".repeat(64), now));
		NoticeVersion version = noticeVersionRepository.saveAndFlush(new NoticeVersion(notice, 2, "001", "정정공고",
				"클라우드 운영 용역", "조달청", "행정안전부", now.minus(Duration.ofDays(3)), deadline,
				"https://www.g2b.go.kr/v1", "g2b/v1.pdf", "a".repeat(64), "b".repeat(64), now));
		Checklist checklist = checklistRepository.saveAndFlush(Checklist.queued(version, now));
		ChecklistItem item = checklistItemRepository.saveAndFlush(new ChecklistItem(checklist, null, 1,
				"제안서 제출", "필수", List.of("제안서"), "PDF", deadline, "전자우편", List.of()));
		transactionTemplate.executeWithoutResult(status -> checklistRepository.findById(checklist.getId())
				.orElseThrow().markReady(List.of(new SubmissionUnit(UnitCode.PROPOSAL, "제안서", "필수", List.of())), now));
		TrackedNotice tracked = trackedNoticeRepository.saveAndFlush(
				new TrackedNotice(user("담당자", suffix).getId(), notice.getId(), now.minusSeconds(1), null));
		if (submitted) {
			mark(tracked);
		}
		Document document = upload(tracked, null);
		Scenario scenario = new Scenario(tracked, document, item);
		ready(scenario, result);
		return scenario;
	}

	private void ready(Scenario scenario, ReviewItem.Status result) {
		Long trackedId = scenario.tracked().getId();
		List<Document> documents = documentRepository.findCurrentDocumentsOrderByIdAsc(trackedId);
		String hash = ReviewAnalysisService.documentSetHash(documents);
		Review review = Review.queued(trackedId, scenario.item().getChecklist().getId(), hash, T0);
		review.markReady(T0);
		reviewRepository.saveAndFlush(review);
		reviewDocumentRepository.saveAllAndFlush(documents.stream()
				.map(document -> new ReviewDocument(review, document.getId())).toList());
		reviewItemRepository.saveAndFlush(new ReviewItem(review, scenario.item().getId(), result,
				"근거", "다음 단계", List.of(), List.of()));
	}

	private void mark(TrackedNotice tracked) {
		submissionMarkRepository.saveAndFlush(new SubmissionMark(
				new SubmissionMarkId(tracked.getId(), "001", "PROPOSAL"), T0));
	}

	private Document upload(TrackedNotice tracked, Document previous) {
		String key = UUID.randomUUID().toString();
		return documentRepository.saveAndFlush(new Document(tracked.getId(), previous, "제안서.pdf",
				"application/pdf", 128L, key + ".pdf", key, "a".repeat(64), T0, null));
	}

	private DeadlineReminderService service(Instant now) {
		return new DeadlineReminderService(trackedNoticeRepository, noticeVersionRepository, checklistRepository,
				checklistItemRepository, submissionMarkRepository, currentReviewLookup, reviewItemRepository,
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
