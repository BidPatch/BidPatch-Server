package com.bidpatch.server.mail.outbox;

import static com.bidpatch.server.mail.outbox.EmailOutbox.AUTO_REVIEW_TEMPLATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.outbox.EmailOutboxSchemaMigration.Check;
import com.bidpatch.server.mail.outbox.EmailOutboxSchemaMigration.Column;
import com.bidpatch.server.notification.deadline.DeadlineReminderService;
import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationTargetTab;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.notification.service.AutoReviewEmailService;
import com.bidpatch.server.notification.service.NotificationDeliveryPolicy;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class AutoReviewEmailTests {

	private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");

	@Test
	void onlyM2ExpiresAtEarlierOfDeadlineAndOneDay() {
		for (NotificationType type : List.of(NotificationType.REVISION_READY, NotificationType.DEADLINE_APPROACHING)) {
			EmailOutbox automatic = email(type.name(), null);
			assertThat(automatic.isAutoReviewMail()).isFalse();
			assertThat(automatic.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
			assertThat(automatic.getExpiresAt()).isNull();
		}
		assertThat(AUTO_REVIEW_TEMPLATE).isEqualTo("AUTO_REVIEW_ACTION_REQUIRED_V2");
		assertThat(email(AUTO_REVIEW_TEMPLATE, null).getExpiresAt()).isEqualTo(NOW.plusSeconds(86400));
		assertThat(email(AUTO_REVIEW_TEMPLATE, NOW.plusSeconds(172800)).getExpiresAt())
				.isEqualTo(NOW.plusSeconds(86400));
		assertThat(email(AUTO_REVIEW_TEMPLATE, NOW.plusSeconds(60)).getExpiresAt()).isEqualTo(NOW.plusSeconds(60));
	}

	@Test
	void canClaimAtCreationAndRetryWithoutExtendingExpiry() {
		EmailOutbox mail = email(AUTO_REVIEW_TEMPLATE, null);
		assertThat(mail.isAutoReviewMail()).isTrue();
		assertThat(mail.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
		assertThat(mail.getNextAttemptAt()).isEqualTo(NOW);
		assertThat(mail.getAttemptCount()).isZero();
		assertThat(mail.getApprovedAt()).isNull();
		assertThatThrownBy(() -> mail.claim(NOW.minusNanos(1), NOW.plusSeconds(10)))
				.isInstanceOf(IllegalStateException.class);
		mail.claim(NOW, NOW.plusSeconds(10));
		assertThat(mail.getStatus()).isEqualTo(EmailOutbox.Status.SENDING);
		assertThat(mail.getAttemptCount()).isOne();
		assertThatThrownBy(() -> mail.claim(NOW, NOW.plusSeconds(10))).isInstanceOf(IllegalStateException.class);
		Instant retry = NOW.plusSeconds(60);
		mail.markRetry(NOW, retry, "TEMPORARY");
		assertThatThrownBy(() -> mail.claim(retry.minusNanos(1), retry.plusSeconds(10)))
				.isInstanceOf(IllegalStateException.class);
		mail.claim(retry, retry.plusSeconds(10));
		assertThat(mail.getExpiresAt()).isEqualTo(NOW.plusSeconds(86400));
		assertThat(mail.getAttemptCount()).isEqualTo(2);
		mail.markSent(retry);
		assertThat(mail.getApprovedAt()).isNull();
		assertThatThrownBy(() -> mail.claim(retry, retry.plusSeconds(10))).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void cannotCreateOrClaimLegacyMailEvenIfPreviouslyApproved() {
		String legacy = NotificationType.AUTO_REVIEW_ACTION_REQUIRED.name();
		assertThatThrownBy(() -> email(legacy, null)).isInstanceOf(IllegalArgumentException.class);
		// JPA로 읽은 과거 상태를 재현한다. 쿼리가 잘못된 행을 반환해도 점유해서는 안 된다.
		EmailOutbox mail = email(AUTO_REVIEW_TEMPLATE, null);
		ReflectionTestUtils.setField(mail, "templateCode", legacy);
		assertThat(mail.isAutoReviewMail()).isFalse();
		assertThatThrownBy(() -> mail.claim(NOW, NOW.plusSeconds(10))).isInstanceOf(IllegalStateException.class);
		ReflectionTestUtils.setField(mail, "approvedAt", NOW.minusSeconds(60));
		assertThatThrownBy(() -> mail.claim(NOW, NOW.plusSeconds(10))).isInstanceOf(IllegalStateException.class);
		ReflectionTestUtils.setField(mail, "status", EmailOutbox.Status.SENDING);
		ReflectionTestUtils.setField(mail, "lockedUntil", NOW.minusSeconds(1));
		assertThatThrownBy(() -> mail.claim(NOW, NOW.plusSeconds(10))).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void deliveryRequiresTheCurrentReviewAndTheOriginalMode() {
		UserRepository users = mock(UserRepository.class);
		TrackedNoticeRepository tracks = mock(TrackedNoticeRepository.class);
		NotificationRepository notifications = mock(NotificationRepository.class);
		AutoReviewEmailService reviews = mock(AutoReviewEmailService.class);
		EmailSender sender = mock(EmailSender.class);
		NotificationDeliveryPolicy policy = new NotificationDeliveryPolicy(users, tracks, notifications,
				mock(DeadlineReminderService.class), reviews, sender);
		EmailOutbox mail = email(AUTO_REVIEW_TEMPLATE, null);
		User user = new User("담당자", mail.getRecipientEmail(), "hash", NOW);
		TrackedNotice tracked = new TrackedNotice(1L, 4L, NOW, null);
		ReflectionTestUtils.setField(tracked, "id", 2L);
		Notification notification = new Notification(1L, 2L, NotificationType.AUTO_REVIEW_ACTION_REQUIRED,
				"제목", "본문", NotificationTargetTab.CHECKLIST, 5L, null, 6L, "key", NOW);
		when(users.findById(1L)).thenReturn(Optional.of(user));
		when(tracks.findByIdAndUserIdAndUntrackedAtIsNull(2L, 1L)).thenReturn(Optional.of(tracked));
		when(notifications.findById(3L)).thenReturn(Optional.of(notification));
		when(reviews.current(notification, NOW)).thenReturn(Optional.of(new EmailOutboxRequest(
				1L, 2L, 3L, AUTO_REVIEW_TEMPLATE, "email:key", "subject", "body", null, mail.getExpiresAt())));
		assertThat(policy.prepare(mail, NOW).message().to()).isEqualTo(user.getEmail());
		when(reviews.current(notification, NOW)).thenReturn(Optional.empty());
		assertThat(policy.prepare(mail, NOW).skipReason()).isEqualTo("REVIEW_NO_LONGER_APPLICABLE");
		when(sender.isLive()).thenReturn(true);
		assertThat(policy.prepare(mail, NOW).skipReason()).isEqualTo("DELIVERY_MODE_CHANGED");
		assertThat(policy.prepare(mail, mail.getExpiresAt()).skipReason()).isEqualTo("EXPIRED");
		assertThat(policy.prepare(email(AUTO_REVIEW_TEMPLATE + "_OTHER", null), NOW).skipReason())
				.isEqualTo("UNKNOWN_TEMPLATE");
	}

	@Test
	void enumAndVarcharPreserveExistingStatusAndIndependentChecks() {
		assertThat(Arrays.stream(EmailOutbox.Status.values()).map(Enum::name))
				.allMatch(name -> name.length() <= 16);
		Column legacy = new Column("enum", "enum('SENT','SENDING','PENDING','FAILED','SKIPPED')", 7,
				false, "PENDING", "utf8mb4", "utf8mb4_bin", "", "");
		List<String> changes = EmailOutboxSchemaMigration.changes(legacy, List.of());
		assertThat(changes).singleElement().asString().contains(
				"'SENT','SENDING','PENDING','FAILED','SKIPPED','WAITING_APPROVAL','REJECTED','CANCELLED'",
				"character set utf8mb4 collate utf8mb4_bin not null default 'PENDING'");
		Check other = new Check("ck_other", "attempt_count >= 0", true);
		Check simple = new Check("old", "(`status` in (_utf8mb4'PENDING', _utf8mb4'SENT'))", true);
		List<String> update = EmailOutboxSchemaMigration.changes(varchar(16), List.of(other, simple));
		assertThat(update).hasSize(2);
		assertThat(update.get(0)).isEqualTo("drop check `old`");
		assertThat(update.get(1)).contains("WAITING_APPROVAL", "CANCELLED", "REJECTED");
		String clause = update.get(1).substring(update.get(1).indexOf('('));
		assertThat(EmailOutboxSchemaMigration.changes(varchar(16), List.of(new Check("new", clause, true))))
				.isEmpty();
	}

	@Test
	void migrationAbortsOnUnknownSchemaOrDeniedAccess() throws Exception {
		assertThatThrownBy(() -> EmailOutboxSchemaMigration.changes(varchar(15), List.of()))
				.isInstanceOf(IllegalStateException.class);
		Check compound = new Check("compound", "(status in ('PENDING') or sent_at is not null)", true);
		assertThatThrownBy(() -> EmailOutboxSchemaMigration.changes(varchar(16), List.of(compound)))
				.isInstanceOf(IllegalStateException.class);
		DataSource denied = mock(DataSource.class);
		when(denied.getConnection()).thenThrow(new SQLException("permission denied"));
		EmailOutboxSchemaMigration migration = new EmailOutboxSchemaMigration(new JdbcTemplate(denied));
		assertThatThrownBy(migration::initialize).isInstanceOf(CannotGetJdbcConnectionException.class);
	}

	private Column varchar(int length) {
		return new Column("varchar", "varchar(" + length + ")", length, false, null, "utf8mb4", "utf8mb4_bin", "", "");
	}

	private EmailOutbox email(String template, Instant expiresAt) {
		return new EmailOutbox(1L, 2L, 3L, template, "email:key", "user@example.test", "subject", "body", null,
				expiresAt, true, NOW);
	}
}
