package com.bidpatch.server.mail.outbox;

import static com.bidpatch.server.mail.outbox.EmailOutbox.Action.APPROVE;
import static com.bidpatch.server.mail.outbox.EmailOutbox.Action.CANCEL;
import static com.bidpatch.server.mail.outbox.EmailOutbox.Action.REJECT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bidpatch.server.mail.outbox.EmailOutboxSchemaMigration.Check;
import com.bidpatch.server.mail.outbox.EmailOutboxSchemaMigration.Column;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.dto.DecideEmailRequest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

class EmailApprovalTests {

	private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");
	private static final NotificationType M2 = NotificationType.AUTO_REVIEW_ACTION_REQUIRED;

	@Test
	void onlyM2RequiresApprovalAndExpiresAtEarlierOfDeadlineAndOneDay() {
		for (NotificationType type : List.of(NotificationType.REVISION_READY, NotificationType.DEADLINE_APPROACHING)) {
			EmailOutbox automatic = email(type, null);
			assertThat(automatic.getStatus()).isEqualTo(EmailOutbox.Status.PENDING);
			assertThat(automatic.getExpiresAt()).isNull();
			assertThat(automatic.allowedActions(NOW)).isEmpty();
			assertThat(automatic.decide(APPROVE, 0, NOW)).isFalse();
		}
		assertThat(email(M2, null).getExpiresAt()).isEqualTo(NOW.plusSeconds(86400));
		assertThat(email(M2, NOW.plusSeconds(172800)).getExpiresAt()).isEqualTo(NOW.plusSeconds(86400));
		EmailOutbox draft = email(M2, NOW.plusSeconds(60));
		assertThat(draft.getExpiresAt()).isEqualTo(NOW.plusSeconds(60));
		assertThat(draft.getStatus()).isEqualTo(EmailOutbox.Status.WAITING_APPROVAL);
		assertThat(draft.allowedActions(NOW)).containsExactly(APPROVE, REJECT);
		assertThatThrownBy(() -> draft.claim(NOW, NOW.plusSeconds(10))).isInstanceOf(IllegalStateException.class);
		assertThat(draft.decide(APPROVE, 1, NOW)).isFalse();
		assertThat(draft.decide(APPROVE, 0, NOW.plusSeconds(60))).isFalse();
	}

	@Test
	void graceEndsExactlyAtDueTimeAndDoesNotReopenOnRetry() {
		EmailOutbox draft = email(M2, null);
		assertThat(draft.decide(APPROVE, 0, NOW)).isTrue();
		Instant due = NOW.plusSeconds(30);
		assertThat(draft.cancelUntil()).isEqualTo(due);
		assertThat(draft.allowedActions(due.minusNanos(1))).containsExactly(CANCEL);
		assertThat(draft.decide(CANCEL, 0, due)).isFalse();
		assertThatThrownBy(() -> draft.claim(due.minusNanos(1), due.plusSeconds(10)))
				.isInstanceOf(IllegalStateException.class);
		draft.claim(due, due.plusSeconds(10));
		draft.markRetry(due, due.plusSeconds(60), "TEMPORARY");
		assertThat(draft.cancelUntil()).isNull();
		assertThat(draft.allowedActions(due)).isEmpty();
		assertThat(draft.decide(CANCEL, 0, due)).isFalse();
	}

	@Test
	void rejectedAndCancelledAreTerminal() {
		EmailOutbox rejected = email(M2, null);
		assertThat(rejected.decide(REJECT, 0, NOW)).isTrue();
		assertThat(rejected.getRejectedAt()).isEqualTo(NOW);
		assertThat(rejected.getApprovedAt()).isNull();
		EmailOutbox cancelled = email(M2, null);
		assertThat(cancelled.decide(APPROVE, 0, NOW)).isTrue();
		assertThat(cancelled.decide(CANCEL, 0, NOW.plusSeconds(29))).isTrue();
		assertThat(cancelled.getCancelledAt()).isEqualTo(NOW.plusSeconds(29));
		assertThat(cancelled.getApprovedAt()).isEqualTo(NOW);
		for (EmailOutbox draft : List.of(cancelled, rejected)) {
			assertThat(draft.decide(APPROVE, 0, NOW.plusSeconds(45))).isFalse();
			assertThatThrownBy(() -> draft.claim(NOW.plusSeconds(50), NOW.plusSeconds(60)))
					.isInstanceOf(IllegalStateException.class);
		}
	}

	@Test
	void actionMustBeExplicit() {
		ObjectMapper mapper = new ObjectMapper();
		assertThatThrownBy(() -> mapper.readValue("{\"action\":0,\"revision\":0}", DecideEmailRequest.class))
				.isInstanceOf(JacksonException.class);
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

	private EmailOutbox email(NotificationType type, Instant expiresAt) {
		return new EmailOutbox(1L, 2L, 3L, type.name(), "key", "user@example.test", "subject", "body", null,
				expiresAt, true, NOW);
	}
}
