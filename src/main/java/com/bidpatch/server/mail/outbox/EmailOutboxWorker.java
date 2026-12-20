package com.bidpatch.server.mail.outbox;

import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.notification.service.NotificationDeliveryPolicy;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code email_outbox}의 메일을 보낸다. 짧은 트랜잭션에서 행을 점유하고, SMTP 전송은 트랜잭션 밖에서 한다.
 * 전송 성공 뒤 결과 저장 전에 서버가 멈추면 점유가 만료된 뒤 한 번 더 보낼 수 있다(최소 1회 전달).
 */
@Component
public class EmailOutboxWorker {

	private static final Logger log = LoggerFactory.getLogger(EmailOutboxWorker.class);

	static final int BATCH_SIZE = 10;
	static final Duration LOCK_DURATION = Duration.ofMinutes(5);
	static final Duration RETENTION = Duration.ofDays(30);
	private static final List<Duration> BACKOFF = List.of(
			Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15), Duration.ofHours(1));

	private final EmailOutboxRepository outboxRepository;
	private final EmailOutboxService emailOutboxService;
	private final NotificationDeliveryPolicy notificationDeliveryPolicy;
	private final EmailSender emailSender;
	private final TransactionTemplate transactions;
	private final Clock clock;
	private final boolean enabled;
	private final int maxAttempts;

	@Autowired
	public EmailOutboxWorker(
			EmailOutboxRepository outboxRepository,
			EmailOutboxService emailOutboxService,
			NotificationDeliveryPolicy notificationDeliveryPolicy,
			EmailSender emailSender,
			PlatformTransactionManager transactionManager,
			@Value("${bidpatch.mail.outbox.enabled:true}") boolean enabled,
			@Value("${bidpatch.mail.outbox.max-attempts:5}") int maxAttempts
	) {
		this(outboxRepository, emailOutboxService, notificationDeliveryPolicy, emailSender, transactionManager,
				Clock.systemUTC(), enabled, maxAttempts);
	}

	EmailOutboxWorker(
			EmailOutboxRepository outboxRepository,
			EmailOutboxService emailOutboxService,
			NotificationDeliveryPolicy notificationDeliveryPolicy,
			EmailSender emailSender,
			PlatformTransactionManager transactionManager,
			Clock clock,
			boolean enabled,
			int maxAttempts
	) {
		this.outboxRepository = outboxRepository;
		this.emailOutboxService = emailOutboxService;
		this.notificationDeliveryPolicy = notificationDeliveryPolicy;
		this.emailSender = emailSender;
		this.transactions = new TransactionTemplate(transactionManager);
		this.clock = clock;
		this.enabled = enabled;
		this.maxAttempts = Math.max(1, maxAttempts);
	}

	public void poll() {
		if (!enabled) {
			return;
		}
		try {
			processBatch();
		} catch (RuntimeException exception) {
			log.warn("메일 대기열 처리에 실패했습니다", exception);
		}
	}

	public void cleanupScheduled() {
		if (!enabled) {
			return;
		}
		cleanup();
	}

	/** 보낼 차례가 된 메일을 최대 {@value #BATCH_SIZE}건 보내고 처리한 건수를 돌려준다. */
	public int processBatch() {
		emailOutboxService.expireDrafts(clock.instant(), BATCH_SIZE);
		List<Claim> claimed = claimDueWithDeadlockRetry();
		if (claimed == null) {
			return 0;
		}
		for (Claim claim : claimed) {
			deliver(claim);
		}
		return claimed.size();
	}

	private List<Claim> claimDueWithDeadlockRetry() {
		try {
			return claimDue();
		} catch (CannotAcquireLockException failure) {
			// MySQL이 교착 상태로 점유 트랜잭션을 롤백한 경우에만 새 트랜잭션에서 한 번 다시 조회한다.
			// 외부 트랜잭션에 참여 중이거나 발송을 시작한 경우에는 재시도하지 않는다.
			if (TransactionSynchronizationManager.isActualTransactionActive()
					|| !(failure.getMostSpecificCause() instanceof SQLException sql)
					|| sql.getErrorCode() != 1213 || !"40001".equals(sql.getSQLState())) {
				throw failure;
			}
			return claimDue();
		}
	}

	private List<Claim> claimDue() {
		Instant now = clock.instant();
		return transactions.execute(status -> {
			List<Claim> ids = new ArrayList<>();
			for (EmailOutbox outbox : outboxRepository.lockDue(now, BATCH_SIZE)) {
				outbox.claim(now, now.plus(LOCK_DURATION));
				ids.add(new Claim(outbox.getId(), outbox.getAttemptCount()));
			}
			return ids;
		});
	}

	public int cleanup() {
		Instant before = clock.instant().minus(RETENTION);
		Integer deleted = transactions.execute(status -> outboxRepository.deleteFinishedBefore(
				List.of(EmailOutbox.Status.SENT, EmailOutbox.Status.SKIPPED, EmailOutbox.Status.FAILED,
						EmailOutbox.Status.REJECTED, EmailOutbox.Status.CANCELLED), before));
		return deleted == null ? 0 : deleted;
	}

	private void deliver(Claim claim) {
		Long id = claim.id();
		try {
			Optional<EmailOutbox> loaded = outboxRepository.findById(id).filter(claim::owns);
			if (loaded.isEmpty()) {
				return;
			}
			EmailOutbox outbox = loaded.get();
			if (!outbox.getLockedUntil().isAfter(clock.instant())) {
				return;
			}
			NotificationDeliveryPolicy.Delivery delivery = notificationDeliveryPolicy.prepare(outbox, clock.instant());
			if (delivery.skipReason() != null) {
				finish(claim, row -> row.markSkipped(clock.instant(), delivery.skipReason()));
				return;
			}
			Instant sendingAt = clock.instant();
			if (!outbox.getLockedUntil().isAfter(sendingAt)) {
				return;
			}
			if (outbox.getExpiresAt() != null && !outbox.getExpiresAt().isAfter(sendingAt)) {
				finish(claim, row -> row.markSkipped(sendingAt, "EXPIRED"));
				return;
			}
			emailSender.send(delivery.message());
		} catch (RuntimeException exception) {
			String error = describe(exception);
			int attempts = claim.attempts();
			Instant failedAt = clock.instant();
			if (attempts >= maxAttempts) {
				log.warn("메일 발송을 포기했습니다 (outboxId={}, attempts={}, error={})", id, attempts, error);
				finish(claim, row -> row.markFailed(failedAt, error));
			} else {
				Instant next = failedAt.plus(backoff(attempts));
				log.info("메일 발송에 실패해 다시 시도합니다 (outboxId={}, attempts={}, next={})", id, attempts, next);
				finish(claim, row -> row.markRetry(failedAt, next, error));
			}
			return;
		}
		finish(claim, row -> row.markSent(clock.instant()));
	}

	private record Claim(Long id, int attempts) {
		boolean owns(EmailOutbox row) {
			return row.getStatus() == EmailOutbox.Status.SENDING && row.getAttemptCount() == attempts;
		}
	}

	private void finish(Claim claim, Consumer<EmailOutbox> update) {
		transactions.executeWithoutResult(status ->
				outboxRepository.findById(claim.id()).filter(claim::owns).ifPresent(update));
	}

	static Duration backoff(int attempts) {
		int index = Math.min(Math.max(attempts, 1), BACKOFF.size()) - 1;
		return BACKOFF.get(index);
	}

	/** 메일 주소나 본문이 섞이지 않도록 예외 종류만 남긴다. */
	private static String describe(Throwable exception) {
		StringBuilder classes = new StringBuilder();
		Throwable current = exception;
		int depth = 0;
		while (current != null && depth < 4) {
			if (depth > 0) {
				classes.append(" <- ");
			}
			classes.append(current.getClass().getSimpleName());
			current = current.getCause();
			depth++;
		}
		return classes.toString();
	}
}
