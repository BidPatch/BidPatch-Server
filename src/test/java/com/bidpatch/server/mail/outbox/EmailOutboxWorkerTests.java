package com.bidpatch.server.mail.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.exception.EmailDeliveryException;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
		"bidpatch.mail.outbox.enabled=false"
})
class EmailOutboxWorkerTests {

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@DynamicPropertySource
	static void redisProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
	}

	@Autowired
	EmailOutboxWorker worker;

	@Autowired
	EmailOutboxService outboxService;

	@Autowired
	EmailOutboxRepository outboxRepository;

	@Autowired
	UserRepository userRepository;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoBean
	EmailSender emailSender;

	private final List<Long> userIds = new ArrayList<>();

	@BeforeEach
	void clearQueue() {
		jdbc.update("delete from email_outbox");
		reset(emailSender);
	}

	@AfterEach
	void cleanup() {
		jdbc.update("delete from email_outbox");
		for (Long userId : userIds) {
			jdbc.update("delete from users where id = ?", userId);
		}
	}

	@Test
	void enqueuesOnlyForVerifiedUsersWithNotificationsOnAndIgnoresDuplicates() {
		User verified = user(true, true);
		User unverified = user(false, true);
		User disabled = user(true, false);

		assertThat(enqueue(verified, "k1")).isPresent();
		assertThat(enqueue(verified, "k1")).isEmpty();
		assertThat(enqueue(unverified, "k2")).isEmpty();
		assertThat(enqueue(disabled, "k3")).isEmpty();
		assertThat(outboxRepository.count()).isEqualTo(1);
		assertThat(outboxRepository.findAll().get(0).getRecipientEmail()).isEqualTo(verified.getEmail());
	}

	@Test
	void sendsPendingMailOnceAndMarksItSent() {
		User user = user(true, true);
		Long id = enqueue(user, "send-once").orElseThrow().getId();

		assertThat(worker.processBatch()).isEqualTo(1);
		assertThat(worker.processBatch()).isZero();

		ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
		verify(emailSender, times(1)).send(sent.capture());
		assertThat(sent.getValue().to()).isEqualTo(user.getEmail());
		assertThat(sent.getValue().subject()).isEqualTo("[BidPatch] 테스트");
		EmailOutbox row = outboxRepository.findById(id).orElseThrow();
		assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
		assertThat(row.getSentAt()).isNotNull();
		assertThat(row.getAttemptCount()).isEqualTo(1);
	}

	@Test
	void retriesWithBackoffAndGivesUpAfterMaxAttempts() {
		Long id = enqueue(user(true, true), "retry").orElseThrow().getId();
		doThrow(new EmailDeliveryException("smtp down", new IllegalStateException("boom")))
				.when(emailSender).send(any());

		Instant before = Instant.now();
		worker.processBatch();
		EmailOutbox first = outboxRepository.findById(id).orElseThrow();
		assertThat(first.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(first.getAttemptCount()).isEqualTo(1);
		assertThat(first.getNextAttemptAt()).isAfter(before.plus(Duration.ofSeconds(50)));
		assertThat(first.getLastError()).isEqualTo("EmailDeliveryException <- IllegalStateException");

		for (int attempt = 2; attempt <= 5; attempt++) {
			makeDue(id);
			worker.processBatch();
		}
		EmailOutbox last = outboxRepository.findById(id).orElseThrow();
		assertThat(last.getStatus()).isEqualTo(EmailOutbox.Status.FAILED);
		assertThat(last.getAttemptCount()).isEqualTo(5);
		makeDue(id);
		assertThat(worker.processBatch()).isZero();
		verify(emailSender, times(5)).send(any());
	}

	@Test
	void skipsMailWhenUserTurnedNotificationsOffOrMailExpired() {
		User user = user(true, true);
		Long disabledId = enqueue(user, "skip-disabled").orElseThrow().getId();
		User other = user(true, true);
		Long expiredId = transactions.execute(status -> outboxService.enqueue(new EmailOutboxRequest(
				other.getId(), null, null, "REVISION_READY", "skip-expired", "[BidPatch] 만료", "본문", null,
				Instant.now().minusSeconds(1)), Instant.now()).orElseThrow().getId());
		jdbc.update("update users set email_notifications_enabled = false where id = ?", user.getId());

		worker.processBatch();

		verify(emailSender, never()).send(any());
		assertThat(outboxRepository.findById(disabledId).orElseThrow().getStatus())
				.isEqualTo(EmailOutbox.Status.SKIPPED);
		assertThat(outboxRepository.findById(disabledId).orElseThrow().getLastError())
				.isEqualTo("NOTIFICATIONS_DISABLED");
		assertThat(outboxRepository.findById(expiredId).orElseThrow().getLastError()).isEqualTo("EXPIRED");
	}

	@Test
	void reclaimsStaleSendingRowsAfterLockExpires() {
		Long id = enqueue(user(true, true), "stale").orElseThrow().getId();
		jdbc.update("update email_outbox set status = 'SENDING', attempt_count = 1,"
				+ " locked_until = ? where id = ?", java.sql.Timestamp.from(Instant.now().minusSeconds(60)), id);

		assertThat(worker.processBatch()).isEqualTo(1);
		verify(emailSender, times(1)).send(any());
		EmailOutbox row = outboxRepository.findById(id).orElseThrow();
		assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
		assertThat(row.getAttemptCount()).isEqualTo(2);
	}

	@RepeatedTest(5)
	void concurrentWorkersDoNotSendTheSameMailTwice() throws Exception {
		List<String> recipients = new ArrayList<>();
		for (int index = 0; index < 4; index++) {
			User recipient = user(true, true);
			recipients.add(recipient.getEmail());
			enqueue(recipient, "concurrent-" + index);
		}
		CountDownLatch start = new CountDownLatch(1);
		doAnswer(invocation -> {
			Thread.sleep(200);
			return null;
		}).when(emailSender).send(any());
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<Integer> first = pool.submit(() -> {
				start.await();
				return worker.processBatch();
			});
			Future<Integer> second = pool.submit(() -> {
				start.await();
				return worker.processBatch();
			});
			start.countDown();
			int handled = first.get(30, TimeUnit.SECONDS) + second.get(30, TimeUnit.SECONDS);
			assertThat(handled).isEqualTo(4);
		} finally {
			pool.shutdownNow();
		}
		ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
		verify(emailSender, times(4)).send(sent.capture());
		assertThat(sent.getAllValues()).extracting(EmailMessage::to).containsExactlyInAnyOrderElementsOf(recipients);
		assertThat(outboxRepository.findAll()).hasSize(4)
				.allMatch(row -> row.getStatus() == EmailOutbox.Status.SENT && row.getAttemptCount() == 1);
	}

	@Test
	void cleanupDeletesFinishedRowsOlderThanRetention() {
		Long oldId = enqueue(user(true, true), "old").orElseThrow().getId();
		Long freshId = enqueue(user(true, true), "fresh").orElseThrow().getId();
		worker.processBatch();
		jdbc.update("update email_outbox set updated_at = ? where id = ?",
				java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(31))), oldId);

		assertThat(worker.cleanup()).isEqualTo(1);
		assertThat(outboxRepository.findById(oldId)).isEmpty();
		assertThat(outboxRepository.findById(freshId)).isPresent();
	}

	@Test
	void backoffGrowsAndCapsAtOneHour() {
		assertThat(EmailOutboxWorker.backoff(1)).isEqualTo(Duration.ofMinutes(1));
		assertThat(EmailOutboxWorker.backoff(2)).isEqualTo(Duration.ofMinutes(5));
		assertThat(EmailOutboxWorker.backoff(3)).isEqualTo(Duration.ofMinutes(15));
		assertThat(EmailOutboxWorker.backoff(4)).isEqualTo(Duration.ofHours(1));
		assertThat(EmailOutboxWorker.backoff(9)).isEqualTo(Duration.ofHours(1));
	}

	private Optional<EmailOutbox> enqueue(User user, String dedupKey) {
		return transactions.execute(status -> outboxService.enqueue(new EmailOutboxRequest(
				user.getId(), null, null, "REVISION_READY", dedupKey, "[BidPatch] 테스트", "본문", "<p>본문</p>", null),
				Instant.now()));
	}

	private void makeDue(Long id) {
		jdbc.update("update email_outbox set next_attempt_at = ? where id = ?",
				java.sql.Timestamp.from(Instant.now().minusSeconds(1)), id);
	}

	private User user(boolean verified, boolean notifications) {
		User user = new User("메일", UUID.randomUUID() + "@example.test", "test-hash",
				verified ? Instant.parse("2026-12-18T00:00:00Z") : null);
		user.updateEmailNotifications(notifications);
		User saved = userRepository.saveAndFlush(user);
		userIds.add(saved.getId());
		return saved;
	}
}
