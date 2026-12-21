package com.bidpatch.server.mail.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.notification.service.NotificationDeliveryPolicy;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class EmailClaimTests {
	private static final Instant NOW = Instant.parse("2026-12-19T07:00:00Z");
	private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
	private final EmailOutboxRepository repository = mock(EmailOutboxRepository.class);
	private final EmailSender sender = mock(EmailSender.class);
	private final NotificationDeliveryPolicy policy = mock(NotificationDeliveryPolicy.class);
	private final EmailOutboxWorker worker = new EmailOutboxWorker(repository, policy, sender, manager,
			Clock.fixed(NOW, ZoneOffset.UTC), true, 3);

	EmailClaimTests() {
		when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
	}

	private CannotAcquireLockException rollback(int code) {
		return new CannotAcquireLockException("rollback", new SQLException("transaction", "40001", code));
	}

	private EmailOutbox mail(long id) {
		EmailOutbox row = new EmailOutbox(1L, 2L, 3L, EmailOutbox.AUTO_REVIEW_TEMPLATE, "claim-" + id, "to@example.test",
				"제목", "본문", null, null, true, NOW);
		ReflectionTestUtils.setField(row, "id", id);
		return row;
	}

	@Test
	void discardsRolledBackClaimsBeforeSending() {
		EmailOutbox discarded = mail(1L);
		EmailOutbox committed = mail(2L);
		when(repository.lockDue(NOW, EmailOutboxWorker.BATCH_SIZE)).thenReturn(List.of(discarded))
				.thenReturn(List.of(committed));
		when(repository.findById(2L)).thenReturn(Optional.of(committed));
		EmailMessage message = new EmailMessage("to@example.test", "제목", "본문", null);
		when(policy.prepare(committed, NOW)).thenReturn(new NotificationDeliveryPolicy.Delivery(null, message));
		doThrow(rollback(1213)).doNothing().when(manager).commit(any());

		assertThat(worker.processBatch()).isEqualTo(1);
		verify(repository, never()).findById(1L);
		verify(sender).send(message);
		assertThat(committed.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
	}

	@Test
	void retriesTransientReadFailureBeforeSending() {
		EmailOutbox row = mail(4L);
		when(repository.lockDue(NOW, EmailOutboxWorker.BATCH_SIZE)).thenReturn(List.of(row));
		when(repository.findById(4L)).thenThrow(new TransientDataAccessResourceException("lookup failed"))
				.thenReturn(Optional.of(row));
		assertThat(worker.processBatch()).isOne();
		verifyNoInteractions(sender);
		assertThat(row.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(row.getLastError()).isEqualTo("TransientDataAccessResourceException");
		assertThat(row.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(60));
	}

	@Test
	void rechecksLeaseAndExpiryWhenPreparationTakesTime() {
		for (boolean leaseExpired : List.of(true, false)) {
			Clock clock = mock(Clock.class);
			when(clock.instant()).thenReturn(NOW);
			EmailOutbox row = mail(5L);
			Instant limit = leaseExpired ? NOW.plus(EmailOutboxWorker.LOCK_DURATION) : NOW.plusSeconds(1);
			when(repository.lockDue(NOW, EmailOutboxWorker.BATCH_SIZE)).thenReturn(List.of(row));
			when(repository.findById(5L)).thenReturn(Optional.of(row));
			when(policy.prepare(row, NOW)).thenAnswer(invocation -> {
				when(clock.instant()).thenReturn(limit);
				return new NotificationDeliveryPolicy.Delivery(null,
						new EmailMessage("to@example.test", "제목", "본문", null));
			});
			if (!leaseExpired) {
				ReflectionTestUtils.setField(row, "expiresAt", limit);
			}
			assertThat(new EmailOutboxWorker(repository, policy, sender, manager, clock, true, 3).processBatch()).isOne();
			verify(policy).prepare(row, NOW);
			verifyNoInteractions(sender);
			assertThat(row.getStatus()).isEqualTo(leaseExpired ? EmailOutbox.Status.SENDING : EmailOutbox.Status.SKIPPED);
			if (!leaseExpired) {
				assertThat(row.getLastError()).isEqualTo("EXPIRED");
			}
		}
	}

	@Test
	void surfacesRepeatedDeadlockWithoutSending() {
		doThrow(rollback(1213)).when(manager).commit(any());
		assertThatThrownBy(worker::processBatch).isInstanceOf(CannotAcquireLockException.class);
		verify(manager, times(2)).getTransaction(any());
		verifyNoInteractions(sender);
	}

	@Test
	void doesNotRetryUnrelatedLockFailure() {
		CannotAcquireLockException failure = rollback(1205);
		doThrow(failure).when(manager).commit(any());
		assertThatThrownBy(worker::processBatch).isSameAs(failure);
		verify(manager).getTransaction(any());
		verifyNoInteractions(sender);
	}

	@Test
	void doesNotRetryInsideAnExistingTransaction() {
		CannotAcquireLockException failure = rollback(1213);
		doThrow(failure).when(manager).commit(any());
		TransactionSynchronizationManager.setActualTransactionActive(true);
		try {
			assertThatThrownBy(worker::processBatch).isSameAs(failure);
			verify(manager).getTransaction(any());
			verifyNoInteractions(sender);
		} finally {
			TransactionSynchronizationManager.setActualTransactionActive(false);
		}
	}

	@Test
	void neverReplaysSentMailWhenRecordingItsResultFails() {
		EmailOutbox committed = mail(3L);
		when(repository.lockDue(NOW, EmailOutboxWorker.BATCH_SIZE)).thenReturn(List.of(committed));
		when(repository.findById(3L)).thenReturn(Optional.of(committed));
		EmailMessage message = new EmailMessage("to@example.test", "제목", "본문", null);
		when(policy.prepare(committed, NOW)).thenReturn(new NotificationDeliveryPolicy.Delivery(null, message));
		doNothing().doThrow(rollback(1213)).when(manager).commit(any());

		assertThatThrownBy(worker::processBatch).isInstanceOf(CannotAcquireLockException.class);
		verify(repository).lockDue(NOW, EmailOutboxWorker.BATCH_SIZE);
		verify(sender).send(message);
	}
}
