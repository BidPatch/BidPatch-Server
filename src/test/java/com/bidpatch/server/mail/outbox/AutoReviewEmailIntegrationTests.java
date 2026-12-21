package com.bidpatch.server.mail.outbox;

import static com.bidpatch.server.mail.outbox.EmailOutbox.AUTO_REVIEW_TEMPLATE;
import static com.bidpatch.server.submission.review.domain.ReviewItem.Status.MISSING;
import static com.bidpatch.server.submission.review.domain.ReviewItem.Status.NEEDS_CONFIRMATION;
import static com.bidpatch.server.submission.review.domain.ReviewItem.Status.NEEDS_UPDATE;
import static com.bidpatch.server.submission.review.domain.ReviewItem.Status.SATISFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.cp9.Cp9Containers;
import com.bidpatch.server.cp9.Cp9Report;
import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.exception.EmailDeliveryException;
import com.bidpatch.server.mail.outbox.AutoReviewFixture.Event;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.notification.service.NotificationDeliveryPolicy;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.dto.NotificationPreferencesRequest;
import com.bidpatch.server.user.service.UserService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.ServletRequestHandledEvent;

@Tag("cp9")
@RecordApplicationEvents
@Import(AutoReviewFixture.class)
@SpringBootTest(properties = {"bidpatch.mail.outbox.enabled=false", "bidpatch.web.base-url=https://app.bidpatch.test/"})
class AutoReviewEmailIntegrationTests extends Cp9Containers {

	@Autowired AutoReviewFixture fixture;
	@Autowired UserService userService;
	@Autowired NotificationRepository notifications;
	@Autowired EmailOutboxRepository outbox;
	@Autowired NotificationDeliveryPolicy policy;
	@Autowired PlatformTransactionManager transactions;
	@Autowired JdbcTemplate jdbc;
	@Autowired EmailOutboxSchemaMigration migration;
	@MockitoBean EmailSender sender;

	@AfterEach
	void removeTestMails() {
		assertThat(jdbc.queryForObject("select database()", String.class)).isEqualTo(SCHEMA);
		outbox.deleteAllInBatch();
	}

	@ParameterizedTest
	@EnumSource(value = ReviewItem.Status.class, names = {"SATISFIED", "NEEDS_CONFIRMATION"})
	void completedReviewWithoutActionStillNotifiesInAppButDoesNotQueueM2(ReviewItem.Status status) {
		Event event = fixture.dispatchReview(status);
		fixture.notifyAgain(event);
		String reason = notification(event).getType().name();
		worker(Instant.now().plusSeconds(60)).processBatch();
		Map<String, Object> observed = Map.of("notifications", notificationCount(event), "notificationType", reason,
				"mailRows", outbox.count(), "senderCalls", senderCalls());
		Map<String, Object> expected = Map.of("notifications", 1, "notificationType", "AUTO_REVIEW_READY", "mailRows", 0L,
				"senderCalls", 0L);
		Cp9Report.record("S06", status.name(), "U1", "V2", "001", status.name(), reason, expected, observed);
		assertThat(observed).isEqualTo(expected);
	}

	@Test
	void mixedNonActionableAndManualReviewsKeepOnlyTheirInAppNotifications() {
		Event mixed = fixture.dispatchReview(SATISFIED, NEEDS_CONFIRMATION);
		Event manual = fixture.dispatchReview(fixture.user(true, true), null, Review.TriggerSource.MANUAL, MISSING);
		assertThat(notification(mixed).getType()).isEqualTo(NotificationType.AUTO_REVIEW_READY);
		assertThat(notification(manual).getType()).isEqualTo(NotificationType.REVIEW_READY);
		assertThat(outbox.count()).isZero();
		assertThat(worker(Instant.now()).processBatch()).isZero();
		assertThat(senderCalls()).isZero();
	}

	@Test
	void sendsImmediatelyWithoutApproval(ApplicationEvents requests) {
		Event event = fixture.dispatchReview(NEEDS_UPDATE, MISSING, NEEDS_CONFIRMATION);
		Notification notification = notification(event);
		assertThat(notificationCount(event)).isOne();
		assertThat(notification.getType()).isEqualTo(NotificationType.AUTO_REVIEW_ACTION_REQUIRED);
		assertThat(notification.getDedupKey()).isEqualTo("review-ready:" + event.owner() + ":" + event.review());
		EmailOutbox pending = row(event);
		assertThat(pending.getTemplateCode()).isEqualTo(AUTO_REVIEW_TEMPLATE);
		assertThat(pending.getDedupKey()).isEqualTo("email:" + notification.getDedupKey());
		assertThat(pending.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(pending.getCreatedAt()).isEqualTo(notification.getCreatedAt());
		assertThat(pending.getNextAttemptAt()).isEqualTo(pending.getCreatedAt());
		assertThat(pending.getApprovedAt()).isNull();
		assertThat(pending.getAttemptCount()).isZero();
		assertThat(pending.getSimulated()).isTrue();
		assertThat(senderCalls()).isZero();

		assertThat(worker(pending.getCreatedAt()).processBatch()).isOne();
		EmailOutbox result = row(event);
		long approvals = requests.stream(ServletRequestHandledEvent.class)
				.filter(request -> request.getRequestUrl().equals("/api/v1/notifications/" + event.notification() + "/email"))
				.count();
		record("AUTO_SENT", "MIXED_REVIEW", result.getStatus().name(),
				Map.of("approvalRequests", 0L, "m2", 1, "senderCalls", 1L, "status", "SENT"),
				Map.of("approvalRequests", approvals, "m2", m2Count(event), "senderCalls", senderCalls(),
						"status", result.getStatus().name()));
		assertThat(result.getApprovedAt()).isNull();
		assertThat(result.getAttemptCount()).isOne();
		assertThat(result.getSentAt()).isEqualTo(pending.getCreatedAt());
		ArgumentCaptor<EmailMessage> delivered = ArgumentCaptor.forClass(EmailMessage.class);
		verify(sender).send(delivered.capture());
		EmailMessage message = delivered.getValue();
		assertThat(message.to()).isEqualTo(fixture.users.findById(event.owner()).orElseThrow().getEmail());
		assertThat(message.subject()).startsWith("[BidPatch] 정정 후 서류 보완 필요 2건");
		String link = "https://app.bidpatch.test/#/detail?id=" + event.track();
		assertThat(message.textBody()).contains(link + "&tab=checklist");
		assertThat(message.htmlBody()).contains(link + "&amp;tab=checklist");
		for (String body : List.of(message.textBody(), message.htmlBody())) {
			assertThat(body).contains("보완 필요 1건 · 미확인 1건 · 확인 필요 1건", "[보완 필요] 요건 1",
					"[미확인] 요건 2", "다음 조치: 서명 1", "다음 조치: 서명 2")
					.doesNotContain("요건 3", "판정 근거", "승인", "거절", "/email");
		}
	}

	@Test
	void optOutAndBackInDoesNotRevivePendingMail() {
		Event event = pending();
		EmailOutbox before = row(event);
		preference(event, false);
		EmailOutbox skipped = assertSkipped(event, "NOTIFICATIONS_DISABLED");
		assertThat(skipped.getRevision()).isEqualTo(before.getRevision() + 1);
		assertThat(skipped.getAttemptCount()).isZero();
		preference(event, true);
		fixture.notifyAgain(event);
		assertThat(worker(Instant.now().plusSeconds(60)).processBatch()).isZero();
		assertThat(notificationCount(event)).isOne();
		assertThat(m2Count(event)).isOne();
		recordSkipped("OPT_OUT", "OFF_THEN_ON", event, "NOTIFICATIONS_DISABLED");
	}

	@Test
	void replacementBeforeClaimSkipsStaleReview() {
		Event event = pending();
		assertThat(row(event).getAttemptCount()).isZero();
		fixture.upload(event.track(), event.document());
		assertThat(worker(Instant.now()).processBatch()).isOne();
		recordSkipped("STALE_REVIEW", "DOCUMENT_REPLACED", event, "REVIEW_NO_LONGER_APPLICABLE");
		assertThat(fixture.reviews.findById(event.review()).orElseThrow().getStatus()).isEqualTo(Review.Status.READY);
		assertThat(fixture.results.findByReviewIdOrderByChecklistPositionAsc(event.review())).singleElement()
				.extracting(ReviewItem::getStatus).isEqualTo(MISSING);
	}

	@Test
	void repeatedEventAndConcurrentWorkersSendOnlyOnce() throws Exception {
		Event event = pending();
		fixture.notifyAgain(event);
		Instant now = Instant.now();
		CountDownLatch ready = new CountDownLatch(2);
		Callable<Integer> run = () -> {
			ready.countDown();
			assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
			return worker(now).processBatch();
		};
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<Integer> first = pool.submit(run);
			Future<Integer> second = pool.submit(run);
			assertThat(first.get(30, TimeUnit.SECONDS) + second.get(30, TimeUnit.SECONDS)).isOne();
		} finally {
			pool.shutdownNow();
		}
		assertThat(worker(now.plusSeconds(600)).processBatch()).isZero();
		EmailOutbox sent = row(event);
		assertThat(sent.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
		assertThat(sent.getAttemptCount()).isOne();
		record("DEDUPLICATED", "REPEATED_EVENT_TWO_WORKERS", sent.getStatus().name(),
				Map.of("notifications", 1, "m2", 1, "senderCalls", 1L),
				Map.of("notifications", notificationCount(event), "m2", m2Count(event), "senderCalls", senderCalls()));
	}

	@Test
	void workerSkipsRowWhileOptOutOwnsItsLock() throws Exception {
		Event event = pending();
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<?> update = pool.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(state -> {
				preference(event, false);
				locked.countDown();
				try {
					assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
			}));
			try {
				assertThat(locked.await(15, TimeUnit.SECONDS)).isTrue();
				assertThat(worker(Instant.now()).processBatch()).isZero();
			} finally {
				release.countDown();
			}
			update.get(15, TimeUnit.SECONDS);
			assertThat(worker(Instant.now()).processBatch()).isZero();
			assertSkipped(event, "NOTIFICATIONS_DISABLED");
			assertThat(senderCalls()).isZero();
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void optOutDoesNotRecallMailAlreadyHandedToSender() throws Exception {
		Event event = pending();
		CountDownLatch sending = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		doAnswer(invocation -> {
			assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
			sending.countDown();
			assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
			return null;
		}).when(sender).send(any());
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<Integer> delivery = pool.submit(worker(Instant.now())::processBatch);
			try {
				assertThat(sending.await(15, TimeUnit.SECONDS)).isTrue();
				assertThat(row(event).getStatus()).isEqualTo(EmailOutbox.Status.SENDING);
				preference(event, false);
				assertThat(row(event).getStatus()).isEqualTo(EmailOutbox.Status.SENDING);
			} finally {
				release.countDown();
			}
			assertThat(delivery.get(15, TimeUnit.SECONDS)).isOne();
			assertThat(row(event).getStatus()).isEqualTo(EmailOutbox.Status.SENT);
			assertThat(senderCalls()).isOne();
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void optOutAlsoTerminatesRetriesButLeavesOtherRecipientsAlone() {
		Event event = pending();
		doThrow(new EmailDeliveryException("stub", null)).doNothing().when(sender).send(any());
		assertThat(worker(Instant.now()).processBatch()).isOne();
		EmailOutbox retry = row(event);
		assertThat(retry.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(retry.getAttemptCount()).isOne();
		Event other = pending();
		preference(event, false);
		preference(event, true);
		assertThat(worker(retry.getNextAttemptAt()).processBatch()).isOne();
		assertThat(row(other).getStatus()).isEqualTo(EmailOutbox.Status.SENT);
		EmailOutbox skipped = assertSkipped(event, "NOTIFICATIONS_DISABLED");
		assertThat(skipped.getRevision()).isEqualTo(retry.getRevision() + 1);
		assertThat(skipped.getAttemptCount()).isOne();
		assertThat(senderCalls()).isEqualTo(2);
	}

	@Test
	void retriesAfterTransportFailureRevalidateTheOriginalReviewAndKeepTheDeadline() {
		Event changed = pending();
		Event current = pending();
		Instant now = Instant.now();
		doThrow(new EmailDeliveryException("stub", null)).doThrow(new EmailDeliveryException("stub", null))
				.doNothing().when(sender).send(any());
		assertThat(worker(now).processBatch()).isEqualTo(2);
		assertThat(senderCalls()).isEqualTo(2);
		EmailOutbox retry = row(current);
		assertThat(retry.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(retry.getAttemptCount()).isOne();
		assertThat(worker(retry.getNextAttemptAt().minusMillis(1)).processBatch()).isZero();
		fixture.upload(changed.track(), changed.document());
		assertThat(worker(retry.getNextAttemptAt()).processBatch()).isEqualTo(2);
		assertSkipped(changed, "REVIEW_NO_LONGER_APPLICABLE");
		assertThat(row(current).getStatus()).isEqualTo(EmailOutbox.Status.SENT);
		assertThat(row(current).getAttemptCount()).isEqualTo(2);
		assertThat(row(current).getExpiresAt()).isEqualTo(retry.getExpiresAt());
		assertThat(senderCalls()).isEqualTo(3);
	}

	@Test
	void optInOrVerificationDoesNotBackfillPreviousReviews() {
		for (User user : List.of(fixture.user(true, false), fixture.user(false, true))) {
			Event event = fixture.dispatchReview(user, null, Review.TriggerSource.AUTO_REVISION, MISSING);
			assertThat(notification(event).getType()).isEqualTo(NotificationType.AUTO_REVIEW_ACTION_REQUIRED);
			assertThat(event.id()).isNull();
			preference(event, true);
			jdbc.update("update users set email_verified_at = ? where id = ?", Timestamp.from(Instant.now()), user.getId());
			fixture.notifyAgain(event);
			assertThat(notificationCount(event)).isOne();
			assertThat(m2Count(event)).isZero();
			Event next = fixture.dispatchReview(user, null, Review.TriggerSource.AUTO_REVISION, NEEDS_UPDATE);
			assertThat(row(next).getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		}
		assertThat(worker(Instant.now()).processBatch()).isEqualTo(2);
		assertThat(senderCalls()).isEqualTo(2);
	}

	@Test
	void rechecksVerificationAddressAndTrackingBeforeDelivery() {
		Event recipientChanged = pending();
		Event unverified = pending();
		Event untracked = pending();
		Event retracked = pending();
		jdbc.update("update users set email = ? where id = ?", UUID.randomUUID() + "@example.test", recipientChanged.owner());
		jdbc.update("update users set email_verified_at = null where id = ?", unverified.owner());
		jdbc.update("update tracked_notices set untracked_at = ? where id = ?", Timestamp.from(Instant.now()), untracked.track());
		jdbc.update("update tracked_notices set tracked_at = ? where id = ?",
				Timestamp.from(Instant.now().plusSeconds(1)), retracked.track());
		assertThat(worker(Instant.now().plusSeconds(60)).processBatch()).isEqualTo(4);
		assertSkipped(recipientChanged, "RECIPIENT_CHANGED");
		assertSkipped(unverified, "NOTIFICATIONS_DISABLED");
		assertSkipped(untracked, "UNTRACKED");
		assertSkipped(retracked, "UNTRACKED");
		assertThat(senderCalls()).isZero();
	}

	@Test
	void rejectsMissingOrChangedNotificationIdentityAndStoredContent() {
		Event owner = pending();
		Event type = pending();
		Event key = pending();
		Event track = pending();
		Event absent = pending();
		Event subject = pending();
		Event text = pending();
		Event html = pending();
		jdbc.update("update notifications set user_id = ? where id = ?", type.owner(), owner.notification());
		jdbc.update("update notifications set type = 'REVISION_READY' where id = ?", type.notification());
		jdbc.update("update notifications set dedup_key = 'different' where id = ?", key.notification());
		jdbc.update("update notifications set tracked_notice_id = ? where id = ?", owner.track(), track.notification());
		jdbc.update("update email_outbox set notification_id = null where id = ?", absent.id());
		jdbc.update("update email_outbox set subject = 'changed' where id = ?", subject.id());
		jdbc.update("update email_outbox set text_body = 'changed' where id = ?", text.id());
		jdbc.update("update email_outbox set html_body = '<p>changed</p>' where id = ?", html.id());
		assertThat(worker(Instant.now()).processBatch()).isEqualTo(8);
		for (Event event : List.of(owner, type, key, track)) {
			assertSkipped(event, "NOTIFICATION_CHANGED");
		}
		assertSkipped(absent, "NO_NOTIFICATION");
		for (Event event : List.of(subject, text, html)) {
			assertSkipped(event, "DRAFT_CHANGED");
		}
		assertThat(senderCalls()).isZero();
	}

	@Test
	void invalidatesReviewWhenInputsResultOrNoticeChange() {
		Event revised = pending();
		Event collecting = pending();
		Event ended = pending();
		Event deleted = pending();
		Event differentReview = pending();
		Event manual = pending();
		Event failed = pending();
		Event resolved = pending();
		Event checklist = pending();
		Instant now = Instant.now();
		fixture.versions.saveAndFlush(new NoticeVersion(revised.version().getNotice(), 3, "002", "정정공고", "운영 용역",
				"조달청", "행정안전부", now, now.plusSeconds(3600), "https://example.test",
				"notice-v3.pdf", "c".repeat(64), "d".repeat(64), now));
		new TransactionTemplate(transactions).executeWithoutResult(status ->
				fixture.notices.findByIdForUpdate(collecting.version().getNotice().getId()).orElseThrow()
						.startCollection(9L, "002"));
		jdbc.update("update notices set status = 'ENDED' where id = ?", ended.version().getNotice().getId());
		jdbc.update("update documents set deleted_at = ? where id = ?", Timestamp.from(now), deleted.document().getId());
		jdbc.update("update notifications set review_id = ? where id = ?", deleted.review(), differentReview.notification());
		jdbc.update("update reviews set trigger_source = 'MANUAL' where id = ?", manual.review());
		jdbc.update("update reviews set status = 'FAILED' where id = ?", failed.review());
		jdbc.update("update review_items set status = 'SATISFIED' where review_id = ?", resolved.review());
		jdbc.update("update checklists set status = 'FAILED' where notice_version_id = ?", checklist.version().getId());
		List<Event> stale = List.of(revised, collecting, ended, deleted, differentReview, manual, failed, resolved, checklist);
		assertThat(worker(now).processBatch()).isEqualTo(stale.size());
		stale.forEach(event -> assertSkipped(event, "REVIEW_NO_LONGER_APPLICABLE"));
		assertThat(senderCalls()).isZero();
	}

	@ParameterizedTest
	@ValueSource(ints = {-1, 0, 1})
	void deadlineIsExclusive(int offsetMillis) {
		Event event = pending();
		Instant deadline = row(event).getExpiresAt();
		assertThat(deadline).isEqualTo(event.version().getBidDeadlineAt().truncatedTo(ChronoUnit.MICROS));
		assertThat(worker(deadline.plusMillis(offsetMillis)).processBatch()).isOne();
		if (offsetMillis < 0) {
			assertThat(row(event).getStatus()).isEqualTo(EmailOutbox.Status.SENT);
			assertThat(senderCalls()).isOne();
		} else {
			assertSkipped(event, "EXPIRED");
			assertThat(senderCalls()).isZero();
		}
	}

	@Test
	void noDeadlineExpiresAfterOneDayEvenAfterRetryAndRestart() {
		Event event = fixture.dispatchReview(fixture.user(true, true), null, Review.TriggerSource.AUTO_REVISION, MISSING);
		Instant expiresAt = row(event).getCreatedAt().plusSeconds(86400);
		assertThat(row(event).getExpiresAt()).isEqualTo(expiresAt);
		doThrow(new EmailDeliveryException("stub", null)).when(sender).send(any());
		assertThat(worker(expiresAt.minusSeconds(60)).processBatch()).isOne();
		assertThat(row(event).getNextAttemptAt()).isEqualTo(expiresAt);
		assertThat(worker(expiresAt).processBatch()).isOne();
		assertSkipped(event, "EXPIRED");
		assertThat(senderCalls()).isOne();
	}

	@Test
	void neverTransfersSimulatedOrUnknownMailToLiveSenderOrSendsExpiredRealNotice() {
		Event simulated = pending();
		Event unknown = pending();
		jdbc.update("update email_outbox set simulated = null where id = ?", unknown.id());
		when(sender.isLive()).thenReturn(true);
		Event expired = fixture.dispatchReview(fixture.user(true, true), Instant.now().minusSeconds(60),
				Review.TriggerSource.AUTO_REVISION, MISSING);
		assertThat(expired.id()).isNull();
		assertThat(worker(Instant.now()).processBatch()).isEqualTo(2);
		assertSkipped(simulated, "DELIVERY_MODE_CHANGED");
		assertSkipped(unknown, "DELIVERY_MODE_CHANGED");
		assertThat(senderCalls()).isZero();
	}

	@Test
	void refusesUnknownTemplatesAndExcludesPreviouslyApprovedLegacyClaims() {
		Event legacy = pending();
		Event abandoned = pending();
		Event unknown = pending();
		Instant now = Instant.now().plusSeconds(60);
		jdbc.update("update email_outbox set template_code = ?, approved_at = ? where id in (?, ?)",
				"AUTO_REVIEW_ACTION_REQUIRED", Timestamp.from(now.minusSeconds(50)), legacy.id(), abandoned.id());
		jdbc.update("update email_outbox set status = 'SENDING', attempt_count = 1, locked_until = ? where id = ?",
				Timestamp.from(now.minusSeconds(1)), abandoned.id());
		jdbc.update("update email_outbox set template_code = ? where id = ?", AUTO_REVIEW_TEMPLATE + "_OTHER", unknown.id());
		fixture.notifyAgain(legacy);
		preference(legacy, false);
		preference(legacy, true);
		List<EmailOutbox> due = new TransactionTemplate(transactions).execute(status -> outbox.lockDue(now, 10));
		assertThat(due).extracting(EmailOutbox::getId).containsExactly(unknown.id());
		assertThat(policy.prepare(row(legacy), now).skipReason()).isEqualTo("UNKNOWN_TEMPLATE");
		assertThat(worker(now).processBatch()).isOne();
		assertSkipped(unknown, "UNKNOWN_TEMPLATE");
		assertThat(row(legacy).getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(row(abandoned).getStatus()).isEqualTo(EmailOutbox.Status.SENDING);
		assertThat(m2Count(legacy)).isZero();
		assertThat(senderCalls()).isZero();
	}

	@Test
	void outboxConstraintFailureKeepsOneInAppNotificationEvenAfterRedelivery() {
		// 이 테스트 전용 MySQL에서 메일 INSERT만 실패시켜 IDENTITY 발급 후 롤백을 재현한다.
		assertThat(outbox.count()).isZero();
		jdbc.execute("alter table email_outbox add constraint ck_cp9_no_m2 "
				+ "check (template_code <> '" + AUTO_REVIEW_TEMPLATE + "')");
		Event event;
		try {
			event = fixture.dispatchReview(MISSING);
		} finally {
			jdbc.execute("alter table email_outbox drop check ck_cp9_no_m2");
		}
		assertThat(event.id()).isNull();
		fixture.notifyAgain(event);
		assertThat(notifications.countByUserIdAndReadAtIsNull(event.owner())).isOne();
		assertThat(notifications.findLatestIdByUserId(event.owner())).contains(event.notification());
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

	private Event pending() {
		Event event = fixture.dispatchReview(MISSING);
		assertThat(row(event).getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		return event;
	}

	private void preference(Event event, boolean enabled) {
		assertThat(userService.updateNotificationPreferences(event.owner(), new NotificationPreferencesRequest(enabled))
				.emailNotificationsEnabled()).isEqualTo(enabled);
	}

	private Notification notification(Event event) {
		return notifications.findByIdAndUserId(event.notification(), event.owner()).orElseThrow();
	}

	private int notificationCount(Event event) {
		return jdbc.queryForObject("select count(*) from notifications where user_id = ? and review_id = ?",
				Integer.class, event.owner(), event.review());
	}

	private int m2Count(Event event) {
		return jdbc.queryForObject("""
				select count(*) from email_outbox where user_id = ? and notification_id = ? and template_code = ?
				""", Integer.class, event.owner(), event.notification(), AUTO_REVIEW_TEMPLATE);
	}

	private EmailOutbox row(Event event) {
		return outbox.findById(event.id()).orElseThrow();
	}

	private EmailOutbox assertSkipped(Event event, String reason) {
		EmailOutbox skipped = row(event);
		assertThat(skipped.getStatus()).isEqualTo(EmailOutbox.Status.SKIPPED);
		assertThat(skipped.getLastError()).isEqualTo(reason);
		assertThat(skipped.getSentAt()).isNull();
		assertThat(skipped.getLockedUntil()).isNull();
		return skipped;
	}

	private void recordSkipped(String variant, String input, Event event, String reason) {
		EmailOutbox skipped = assertSkipped(event, reason);
		record(variant, input, skipped.getLastError(),
				Map.of("senderCalls", 0L, "reason", reason),
				Map.of("senderCalls", senderCalls(), "reason", skipped.getLastError()));
	}

	private void record(String variant, String input, String reason, Map<String, Object> expected, Map<String, Object> observed) {
		Cp9Report.record("S08", variant, "U1", "V2", "001", input, reason, expected, observed);
		assertThat(observed).isEqualTo(expected);
	}

	private long senderCalls() {
		return mockingDetails(sender).getInvocations().stream()
				.filter(call -> call.getMethod().getName().equals("send")).count();
	}

	private EmailOutboxWorker worker(Instant now) {
		return new EmailOutboxWorker(outbox, policy, sender, transactions, Clock.fixed(now, ZoneOffset.UTC), true, 3);
	}
}
