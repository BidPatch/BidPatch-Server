package com.bidpatch.server.mail.outbox;

import static com.bidpatch.server.mail.outbox.EmailOutbox.Action.APPROVE;
import static com.bidpatch.server.mail.outbox.EmailOutbox.Action.CANCEL;
import static com.bidpatch.server.mail.outbox.EmailOutbox.Action.REJECT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.bidpatch.server.cp9.Cp9Containers;
import com.bidpatch.server.cp9.Cp9Report;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.exception.EmailDeliveryException;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.dto.DecideEmailRequest;
import com.bidpatch.server.notification.dto.NotificationEmailResponse;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.notification.service.EmailDecisionService;
import com.bidpatch.server.notification.service.NotificationDeliveryPolicy;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.dto.NotificationPreferencesRequest;
import com.bidpatch.server.user.repository.UserRepository;
import com.bidpatch.server.user.service.UserService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("cp9")
@SpringBootTest(properties = "bidpatch.mail.outbox.enabled=false")
class EmailDecisionIntegrationTests extends Cp9Containers {

	@Autowired UserRepository users;
	@Autowired UserService userService;
	@Autowired NoticeRepository notices;
	@Autowired NoticeVersionRepository versions;
	@Autowired TrackedNoticeRepository tracks;
	@Autowired ChecklistRepository checklists;
	@Autowired ChecklistItemRepository items;
	@Autowired DocumentRepository documents;
	@Autowired ReviewRepository reviews;
	@Autowired ReviewItemRepository results;
	@Autowired NotificationDispatchService dispatch;
	@Autowired NotificationRepository notifications;
	@Autowired EmailDecisionService decisions;
	@Autowired EmailOutboxRepository outbox;
	@Autowired EmailOutboxService queue;
	@Autowired NotificationDeliveryPolicy policy;
	@Autowired PlatformTransactionManager transactions;
	@Autowired JdbcTemplate jdbc;
	@Autowired EmailOutboxSchemaMigration migration;
	@MockitoBean EmailSender sender;

	private final List<Long> createdRows = new ArrayList<>();

	@AfterEach
	void removeTestMails() {
		outbox.deleteAllByIdInBatch(createdRows);
	}

	@ParameterizedTest
	@EnumSource(value = ReviewItem.Status.class, names = {"SATISFIED", "NEEDS_CONFIRMATION"})
	void completedReviewWithoutActionStillNotifiesInAppButDoesNotQueueM2(ReviewItem.Status status) {
		Draft result = dispatchReview(status);
		notifyAgain(result);
		String reason = notifications.findByIdAndUserId(result.notification(), result.owner())
				.orElseThrow().getType().name();
		Integer inApp = jdbc.queryForObject("select count(*) from notifications where user_id = ?", Integer.class,
				result.owner());
		Integer mailRows = jdbc.queryForObject("""
				select count(*) from email_outbox where user_id = ? and template_code = 'AUTO_REVIEW_ACTION_REQUIRED'
				""", Integer.class, result.owner());
		worker(Instant.now().plusSeconds(60)).processBatch();
		Map<String, Object> observed = Map.of("notifications", inApp, "notificationType", reason, "mailRows", mailRows,
				"senderCalls", senderCalls());
		Map<String, Object> expected = Map.of("notifications", 1, "notificationType", "AUTO_REVIEW_READY", "mailRows", 0,
				"senderCalls", 0L);
		Cp9Report.record("S06", status.name(), "U1", "V2", "001", status.name(), reason, expected, observed);
		assertThat(observed).containsAllEntriesOf(expected);
	}

	@ParameterizedTest
	@EnumSource(EmailOutbox.Action.class)
	void recordsIndependentOutcomes(EmailOutbox.Action action) {
		Draft draft = draft();
		NotificationEmailResponse preview = decisions.getEmail(draft.owner(), draft.notification());
		assertThat(preview.allowedActions()).containsExactly(APPROVE, REJECT);
		assertThat(preview.simulated()).isTrue();
		assertThat(worker(Instant.now()).processBatch()).isZero();
		assertThat(senderCalls()).isZero();

		EmailOutbox.Action first = action == REJECT ? REJECT : APPROVE;
		NotificationEmailResponse decision = decide(draft, first, preview.revision());
		assertThat(decide(draft, first, preview.revision())).isEqualTo(decision);
		assertThat(decision.revision()).isEqualTo(preview.revision() + 1);
		if (first == APPROVE) {
			assertThat(decision.cancelUntil()).isEqualTo(decision.updatedAt().plusSeconds(30));
			assertThat(worker(decision.cancelUntil().minusMillis(1)).processBatch()).isZero();
			assertThat(senderCalls()).isZero();
		}
		if (action == CANCEL) {
			NotificationEmailResponse cancelled = decide(draft, CANCEL, decision.revision());
			assertThat(decide(draft, CANCEL, decision.revision())).isEqualTo(cancelled);
		}
		// 같은 사건 재처리로 대기 초안이 부활하거나 새 메일이 생기면 실패한다.
		notifyAgain(draft);
		Instant afterGrace = decision.updatedAt().plusSeconds(30);
		worker(afterGrace).processBatch();
		worker(afterGrace.plusSeconds(1)).processBatch();
		EmailOutbox result = row(draft);
		String expectedStatus = switch (action) {
			case APPROVE -> "SENT";
			case REJECT -> "REJECTED";
			case CANCEL -> "CANCELLED";
		};
		Map<String, Object> observed = new LinkedHashMap<>();
		observed.put("status", result.getStatus().name());
		observed.put("senderCalls", senderCalls());
		observed.put("approvedAt", result.getApprovedAt());
		observed.put("rejectedAt", result.getRejectedAt());
		observed.put("cancelledAt", result.getCancelledAt());
		observed.put("simulated", result.getSimulated());
		observed.put("decisionRecorded", switch (action) {
			case APPROVE -> result.getApprovedAt() != null && result.getSentAt() != null;
			case REJECT -> result.getRejectedAt() != null && result.getApprovedAt() == null;
			case CANCEL -> result.getCancelledAt() != null && result.getApprovedAt() != null;
		});
		long expectedCalls = action == APPROVE ? 1L : 0L;
		Map<String, Object> expected = Map.of("status", expectedStatus, "senderCalls", expectedCalls,
				"simulated", true, "decisionRecorded", true);
		Cp9Report.record("S08", action.name(), "U1", "V2", "001", action.name(), result.getStatus().name(),
				expected, observed);
		assertThat(observed).containsAllEntriesOf(expected);
	}

	@Test
	void concurrentApproveAndRejectHaveExactlyOneWinner() throws Exception {
		Draft draft = draft();
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<Integer> approve = pool.submit(() -> race(draft, start, APPROVE));
			Future<Integer> reject = pool.submit(() -> race(draft, start, REJECT));
			start.countDown();
			List<Integer> outcomes = List.of(approve.get(15, TimeUnit.SECONDS), reject.get(15, TimeUnit.SECONDS));
			EmailOutbox result = row(draft);
			Map<String, Object> observed = Map.of(
					"conflicts", outcomes.stream().filter(status -> status == 409).count(),
					"accepted", outcomes.stream().filter(status -> status == 200).count(),
					"revision", result.getRevision(), "status", result.getStatus().name(),
					"senderCalls", senderCalls());
			Cp9Report.record("S08", "CONFLICT", "U1", "V2", "001", "APPROVE_AND_REJECT",
					outcomes.contains(409) ? "EMAIL_DECISION_CONFLICT" : null,
					Map.of("conflicts", 1, "accepted", 1, "revision", 1, "senderCalls", 0), observed);
			assertThat(outcomes).containsExactlyInAnyOrder(200, 409);
			assertThat(result.getRevision()).isEqualTo(1);
			assertThat(result.getApprovedAt() != null).isNotEqualTo(result.getRejectedAt() != null);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void workerSkipsRowWhileCancellationOwnsItsLock() throws Exception {
		Draft draft = draft();
		NotificationEmailResponse approved = decide(draft, APPROVE, 0);
		CountDownLatch cancelling = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<?> cancellation = pool.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(state -> {
				assertThat(decide(draft, CANCEL, approved.revision()).status()).isEqualTo(EmailOutbox.Status.CANCELLED);
				cancelling.countDown();
				try {
					assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			}));
			try {
				assertThat(cancelling.await(15, TimeUnit.SECONDS)).isTrue();
				assertThat(worker(approved.cancelUntil()).processBatch()).isZero();
			} finally {
				release.countDown();
			}
			cancellation.get(15, TimeUnit.SECONDS);
			assertThat(worker(approved.cancelUntil().plusSeconds(1)).processBatch()).isZero();
			assertThat(row(draft).getStatus()).isEqualTo(EmailOutbox.Status.CANCELLED);
			assertThat(senderCalls()).isZero();
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void simulationDraftIsNeverTransferredToLiveMode() {
		Draft approved = draft();
		Draft waiting = draft();
		decide(approved, APPROVE, 0);
		when(sender.isLive()).thenReturn(true);
		assertThat(decide(waiting, APPROVE, 0).reasonCode()).isEqualTo("DELIVERY_MODE_CHANGED");
		worker(Instant.now().plusSeconds(60)).processBatch();
		assertThat(row(approved).getLastError()).isEqualTo("DELIVERY_MODE_CHANGED");
		assertThat(senderCalls()).isZero();
	}

	@Test
	void sendingAndSentCannotBeCancelledEvenFromAStaleTab() throws Exception {
		Draft draft = draft();
		NotificationEmailResponse approved = decide(draft, APPROVE, 0);
		CountDownLatch sending = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		doAnswer(invocation -> {
			sending.countDown();
			assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
			return null;
		}).when(sender).send(any());
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<Integer> delivery = pool.submit(worker(approved.cancelUntil())::processBatch);
			try {
				assertThat(sending.await(15, TimeUnit.SECONDS)).isTrue();
				assertThat(row(draft).getStatus()).isEqualTo(EmailOutbox.Status.SENDING);
				assertConflict(draft, approved.revision());
				assertConflict(draft, row(draft).getRevision());
			} finally {
				release.countDown();
			}
			assertThat(delivery.get(15, TimeUnit.SECONDS)).isEqualTo(1);
			assertThat(row(draft).getStatus()).isEqualTo(EmailOutbox.Status.SENT);
			assertConflict(draft, row(draft).getRevision());
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void retryAfterTransportFailureCannotBeCancelledAndRevalidatesTheOriginalReview() {
		Draft draft = draft();
		NotificationEmailResponse approved = decide(draft, APPROVE, 0);
		doThrow(new EmailDeliveryException("test", null)).when(sender).send(any());
		worker(approved.cancelUntil()).processBatch();
		EmailOutbox retry = row(draft);
		assertThat(retry.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(retry.getAttemptCount()).isOne();
		assertConflict(draft, retry.getRevision());
		upload(draft.track(), draft.document());
		worker(retry.getNextAttemptAt()).processBatch();
		assertThat(row(draft).getStatus()).isEqualTo(EmailOutbox.Status.SKIPPED);
		assertThat(senderCalls()).isOne();
	}

	@Test
	void changedDraftOrReviewAndRevokedPreferenceStopDelivery() {
		Draft changed = draft();
		jdbc.update("update email_outbox set text_body = 'changed' where id = ?", changed.id());
		assertThat(decide(changed, APPROVE, 0).reasonCode()).isEqualTo("DRAFT_CHANGED");
		Draft before = draft();
		upload(before.track(), before.document());
		assertThat(decide(before, APPROVE, 0).status()).isEqualTo(EmailOutbox.Status.SKIPPED);
		Draft after = draft();
		decide(after, APPROVE, 0);
		upload(after.track(), after.document());
		Draft optOut = draft();
		decide(optOut, APPROVE, 0);
		userService.updateNotificationPreferences(optOut.owner(), new NotificationPreferencesRequest(false));
		userService.updateNotificationPreferences(optOut.owner(), new NotificationPreferencesRequest(true));
		worker(Instant.now().plusSeconds(60)).processBatch();
		assertThat(row(after).getStatus()).isEqualTo(EmailOutbox.Status.SKIPPED);
		assertThat(row(optOut).getLastError()).isEqualTo("NOTIFICATIONS_DISABLED");
		assertThat(senderCalls()).isZero();
	}

	@Test
	void invalidatesApprovedDraftOnNewVersionRecipientOrBodyChange() {
		Draft revised = draft();
		Draft recipientChanged = draft();
		Draft textChanged = draft();
		Draft untracked = draft();
		Draft collecting = draft();
		for (Draft draft : List.of(revised, recipientChanged, textChanged, untracked, collecting)) {
			assertThat(decide(draft, APPROVE, 0).status()).isEqualTo(EmailOutbox.Status.PENDING);
		}
		Instant now = Instant.now();
		versions.saveAndFlush(new NoticeVersion(revised.version().getNotice(), 3, "002", "정정공고", "운영 용역",
				"조달청", "행정안전부", now, now.plusSeconds(3600), "https://example.test",
				"notice-v3.pdf", "c".repeat(64), "d".repeat(64), now));
		jdbc.update("update users set email = ? where id = ?", UUID.randomUUID() + "@example.test", recipientChanged.owner());
		jdbc.update("update email_outbox set html_body = '<p>changed</p>' where id = ?", textChanged.id());
		jdbc.update("update tracked_notices set untracked_at = ? where id = ?", Timestamp.from(now), untracked.track());

		new TransactionTemplate(transactions).executeWithoutResult(status ->
				notices.findByIdForUpdate(collecting.version().getNotice().getId()).orElseThrow()
						.startCollection(9L, "002"));
		assertThat(worker(now.plusSeconds(60)).processBatch()).isEqualTo(5);
		assertThat(row(collecting).getLastError()).isEqualTo("REVIEW_NO_LONGER_APPLICABLE");
		assertThat(row(revised).getLastError()).isEqualTo("REVIEW_NO_LONGER_APPLICABLE");
		assertThat(row(recipientChanged).getLastError()).isEqualTo("RECIPIENT_CHANGED");
		assertThat(row(textChanged).getLastError()).isEqualTo("DRAFT_CHANGED");
		assertThat(row(untracked).getLastError()).isEqualTo("UNTRACKED");
		assertThat(senderCalls()).isZero();
	}

	@Test
	void excludesLegacyPendingAndAbandonedClaimsAndExpiresWaitingDrafts() {
		Draft pending = draft();
		Draft abandoned = draft();
		Draft expired = draft();
		Instant now = Instant.now().plusSeconds(60);
		jdbc.update("update email_outbox set status = 'PENDING' where id = ?", pending.id());
		jdbc.update("update email_outbox set status = 'SENDING', attempt_count = 1, locked_until = ? where id = ?",
				Timestamp.from(now.minusSeconds(1)), abandoned.id());
		TransactionTemplate template = new TransactionTemplate(transactions);
		List<EmailOutbox> due = template.execute(status -> outbox.lockDue(now, 10));
		assertThat(due).isEmpty();
		worker(now.plusSeconds(86400)).processBatch();
		assertThat(row(pending).getLastError()).isEqualTo("MISSING_APPROVAL");
		assertThat(row(abandoned).getLastError()).isEqualTo("MISSING_APPROVAL");
		assertThat(row(expired).getLastError()).isEqualTo("EXPIRED");
		assertThat(senderCalls()).isZero();
	}

	@Test
	void outboxConstraintFailureKeepsOneInAppNotificationEvenAfterRedelivery() {
		// 이 테스트 전용 MySQL에서 메일 INSERT만 실패시켜 IDENTITY 발급 후 롤백을 재현한다.
		assertThat(outbox.count()).isZero();
		jdbc.execute("alter table email_outbox add constraint ck_cp9_no_m2 "
				+ "check (template_code <> 'AUTO_REVIEW_ACTION_REQUIRED')");
		Draft draft;
		try {
			draft = dispatchReview(ReviewItem.Status.MISSING);
		} finally {
			jdbc.execute("alter table email_outbox drop check ck_cp9_no_m2");
		}
		assertThat(draft.id()).isNull();
		notifyAgain(draft);
		assertThat(notifications.countByUserIdAndReadAtIsNull(draft.owner())).isOne();
		assertThat(notifications.findLatestIdByUserId(draft.owner())).contains(draft.notification());
		assertThat(outbox.count()).isZero();
		assertThat(senderCalls()).isZero();
	}

	@Test
	void checksExistingSchemaAndReplacesLegacyEnumAndVarcharCheckIdempotently() {
		// 이 클래스 전용 컨테이너의 빈 큐에서만 DDL을 실행한다.
		assertThat(outbox.count()).isZero();
		assertThat(migration.migrate()).isFalse();
		jdbc.execute("alter table email_outbox modify column status enum('SENT','SENDING','PENDING','FAILED','SKIPPED')"
				+ " not null default 'PENDING'");
		assertThat(migration.migrate()).isTrue();
		assertThat(migration.migrate()).isFalse();
		assertThat(jdbc.queryForObject("""
				select column_type from information_schema.columns
				where table_schema = database() and table_name = 'email_outbox' and column_name = 'status'
				""", String.class)).startsWith("enum('SENT','SENDING','PENDING','FAILED','SKIPPED',");
		jdbc.execute("alter table email_outbox modify column status varchar(16) not null, "
				+ "add constraint ck_legacy_status check (status in ('PENDING','SENDING','SENT','FAILED','SKIPPED'))");
		assertThat(migration.migrate()).isTrue();
		assertThat(migration.migrate()).isFalse();
	}

	private int race(Draft draft, CountDownLatch start, EmailOutbox.Action action) throws Exception {
		start.await();
		try {
			decide(draft, action, 0);
			return 200;
		} catch (ApplicationException failure) {
			assertThat(failure.getCode()).isEqualTo("EMAIL_DECISION_CONFLICT");
			return failure.getStatus().value();
		}
	}

	private void assertConflict(Draft draft, long revision) {
		assertThatThrownBy(() -> decide(draft, CANCEL, revision)).isInstanceOfSatisfying(
				ApplicationException.class, error -> assertThat(error.getStatus().value()).isEqualTo(409));
	}

	private NotificationEmailResponse decide(Draft draft, EmailOutbox.Action action, long revision) {
		return decisions.decideEmail(draft.owner(), draft.notification(), new DecideEmailRequest(action, revision));
	}

	private EmailOutbox row(Draft draft) {
		return outbox.findById(draft.id()).orElseThrow();
	}

	private long senderCalls() {
		return mockingDetails(sender).getInvocations().stream()
				.filter(call -> call.getMethod().getName().equals("send")).count();
	}

	private EmailOutboxWorker worker(Instant now) {
		return new EmailOutboxWorker(outbox, queue, policy, sender, transactions, Clock.fixed(now, ZoneOffset.UTC), true, 3);
	}

	private Draft draft() {
		Draft draft = dispatchReview(ReviewItem.Status.MISSING);
		assertThat(draft.id()).isNotNull();
		return draft;
	}

	private Draft dispatchReview(ReviewItem.Status status) {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		User user = users.saveAndFlush(new User("담당자", suffix + "@example.test", "test-hash", now));
		Notice notice = notices.saveAndFlush(new Notice("R26BK-M2-" + suffix, Notice.ProcurementRoute.SERVICE,
				Notice.Status.ACTIVE, now, Notice.CollectionStatus.READY, null, now));
		TrackedNotice tracked = tracks.saveAndFlush(new TrackedNotice(user.getId(), notice.getId(), now, null));
		NoticeVersion version = versions.saveAndFlush(new NoticeVersion(notice, 2, "001", "정정공고", "운영 용역",
				"조달청", "행정안전부", now.minusSeconds(60), now.plusSeconds(3600), "https://example.test",
				"notice.pdf", "a".repeat(64), "b".repeat(64), now));
		Checklist checklist = Checklist.queued(version, now);
		checklist.markReady(List.of(), now);
		checklists.saveAndFlush(checklist);
		ChecklistItem item = items.saveAndFlush(new ChecklistItem(checklist, null, 1, "보안서약서",
				"필수", List.of(), "서명", null, "나라장터", List.of()));
		Document document = upload(tracked.getId(), null);
		Review review = Review.queued(tracked.getId(), checklist.getId(),
				ReviewAnalysisService.documentSetHash(List.of(document)), Review.TriggerSource.AUTO_REVISION, now);
		review.markReady(now);
		reviews.saveAndFlush(review);
		results.saveAndFlush(new ReviewItem(review, item.getId(), status, "판정 근거",
				status == ReviewItem.Status.MISSING ? "서명" : null, List.of(), List.of()));
		Draft input = new Draft(null, user.getId(), null, tracked.getId(), version, review.getId(), document);
		notifyAgain(input);
		Long notification = notifications.findLatestIdByUserId(user.getId()).orElseThrow();
		Long rowId = outbox.findByUserIdAndNotificationIdAndTemplateCode(user.getId(), notification,
				"AUTO_REVIEW_ACTION_REQUIRED").map(EmailOutbox::getId).orElse(null);
		if (rowId != null) {
			createdRows.add(rowId);
		}
		return new Draft(rowId, user.getId(), notification, tracked.getId(), version, review.getId(), document);
	}

	private void notifyAgain(Draft draft) {
		dispatch.notifyReviewReady(draft.track(), draft.version().getId(), draft.review(), Review.TriggerSource.AUTO_REVISION,
				draft.version().getTitle(), Instant.now());
	}

	private Document upload(Long track, Document previous) {
		String key = UUID.randomUUID().toString();
		return documents.saveAndFlush(new Document(track, previous, "제안서.pdf", "application/pdf",
				128L, key + ".pdf", key, "a".repeat(64), Instant.now(), null));
	}

	private record Draft(Long id, Long owner, Long notification, Long track, NoticeVersion version, Long review,
			Document document) {}
}
