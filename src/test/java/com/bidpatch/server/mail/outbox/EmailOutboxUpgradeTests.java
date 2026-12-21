package com.bidpatch.server.mail.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.bidpatch.server.BidPatchServerApplication;
import com.bidpatch.server.cp9.Cp9Containers;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** 같은 폐기용 MySQL에서 Hibernate update와 기동 시 제약 변경을 함께 검증한다. */
class EmailOutboxUpgradeTests extends Cp9Containers {

	private static final String APPROVAL_COLUMNS = """
			select count(*) from information_schema.columns
			where table_schema = database() and table_name = 'email_outbox'
			and column_name in ('revision', 'simulated', 'approved_at', 'rejected_at', 'cancelled_at')
			""";

	@Test
	void upgradesPopulatedLegacyQueueAndRestartsWithoutReplayingLegacyMail() {
		List<Map<String, Object>> legacy;
		try (ConfigurableApplicationContext setup = boot()) {
			JdbcTemplate db = setup.getBean(JdbcTemplate.class);
			assertThat(db.getDataSource()).isInstanceOf(DriverManagerDataSource.class);
			assertThat(db.queryForObject("select database()", String.class)).isEqualTo(SCHEMA);
			assertThat(db.queryForObject("select count(*) from email_outbox", Integer.class)).isZero();
			User user = setup.getBean(UserRepository.class).saveAndFlush(
					new User("검증", "upgrade@cp9.example", "test-only", Instant.now()));

			// 기존 인덱스·외래 키를 유지한 채 CP9 직전의 열과 상태 집합을 복원한다.
			db.execute("""
					alter table email_outbox
					drop column revision, drop column simulated, drop column approved_at,
					drop column rejected_at, drop column cancelled_at,
					modify column status enum('PENDING','SENDING','SENT','FAILED','SKIPPED') not null
					""");
			assertThat(db.queryForObject(APPROVAL_COLUMNS, Integer.class)).isZero();
			db.update("""
					insert into email_outbox (user_id, template_code, dedup_key, recipient_email,
					    subject, text_body, status, attempt_count, next_attempt_at, locked_until, sent_at,
					    created_at, updated_at)
					select ?, 'AUTO_REVIEW_ACTION_REQUIRED', concat('old-', state), ?,
					    '보완 요청', concat('이전 본문 ', state), state, if(state='PENDING', 0, 1),
					    utc_timestamp() - interval 10 minute,
					    if(state='SENDING', utc_timestamp() - interval 1 minute, null),
					    if(state='SENT', utc_timestamp() - interval 5 minute, null),
					    utc_timestamp() - interval 10 minute, utc_timestamp() - interval 5 minute
					from (select 'PENDING' as state union all select 'SENDING' union all select 'SENT') old_rows
					""", user.getId(), user.getEmail());
			legacy = queue(db);
			assertThat(legacy).hasSize(3);
		}

		List<Map<String, Object>> mixed;
		Long currentId;
		String recipient;
		try (ConfigurableApplicationContext upgrade = boot()) {
			JdbcTemplate db = upgrade.getBean(JdbcTemplate.class);
			assertThat(db.queryForObject(APPROVAL_COLUMNS, Integer.class)).isEqualTo(5);
			assertThat(queue(db)).isEqualTo(legacy);
			assertThat(db.queryForObject("""
					select count(*) from email_outbox where revision=0 and simulated is null
					and approved_at is null and rejected_at is null and cancelled_at is null
					""", Integer.class)).isEqualTo(3);
			assertThat(db.queryForObject("""
					select column_type from information_schema.columns
					where table_schema=database() and table_name='email_outbox' and column_name='status'
					""", String.class)).contains("WAITING_APPROVAL", "REJECTED", "CANCELLED");
			assertThat(upgrade.getBean(EmailOutboxSchemaMigration.class).migrate()).isFalse();
			verifyWorkerCannotSend(upgrade);
			assertThat(queue(db)).isEqualTo(legacy);

			// 구 버전에서 승인한 행도 새 M2로 바뀌어서는 안 된다. M1, M3는 아직 발송 시각 전이다.
			db.update("""
					insert into email_outbox (user_id, template_code, dedup_key, recipient_email,
					    subject, text_body, status, attempt_count, next_attempt_at, locked_until,
					    approved_at, rejected_at, cancelled_at, simulated, created_at, updated_at)
					select u.id, template, concat('history-', label), u.email, '제목', '본문', state, attempts,
					    if(template='AUTO_REVIEW_ACTION_REQUIRED', utc_timestamp() - interval 1 hour,
					        utc_timestamp() + interval 1 day),
					    if(state='SENDING', utc_timestamp() - interval 1 minute, null),
					    if(approved, utc_timestamp() - interval 1 hour, null),
					    if(state='REJECTED', utc_timestamp() - interval 1 hour, null),
					    if(state='CANCELLED', utc_timestamp() - interval 1 hour, null),
					    true, utc_timestamp() - interval 2 hour, utc_timestamp() - interval 1 hour
					from users u cross join (
					    select 'waiting' label, 'AUTO_REVIEW_ACTION_REQUIRED' template,
					        'WAITING_APPROVAL' state, 0 attempts, false approved
					    union all select 'approved', 'AUTO_REVIEW_ACTION_REQUIRED', 'PENDING', 0, true
					    union all select 'retry', 'AUTO_REVIEW_ACTION_REQUIRED', 'PENDING', 2, true
					    union all select 'sending', 'AUTO_REVIEW_ACTION_REQUIRED', 'SENDING', 1, true
					    union all select 'rejected', 'AUTO_REVIEW_ACTION_REQUIRED', 'REJECTED', 0, false
					    union all select 'cancelled', 'AUTO_REVIEW_ACTION_REQUIRED', 'CANCELLED', 0, true
					    union all select 'failed', 'AUTO_REVIEW_ACTION_REQUIRED', 'FAILED', 5, true
					    union all select 'skipped', 'AUTO_REVIEW_ACTION_REQUIRED', 'SKIPPED', 0, false
					    union all select 'm1', 'REVISION_READY', 'PENDING', 0, false
					    union all select 'm3', 'DEADLINE_APPROACHING', 'PENDING', 0, false
					) history where u.email = 'upgrade@cp9.example'
					""");
			AutoReviewFixture fixture = upgrade.getBean(AutoReviewFixture.class);
			AutoReviewFixture.Event event = fixture.dispatchReview(ReviewItem.Status.MISSING);
			currentId = event.id();
			recipient = fixture.users.findById(event.owner()).orElseThrow().getEmail();
			assertThat(currentId).isNotNull();
			mixed = db.queryForList("select * from email_outbox order by id");
			assertThat(mixed).hasSize(14);
		}

		List<Map<String, Object>> processed;
		try (ConfigurableApplicationContext first = boot()) {
			JdbcTemplate db = first.getBean(JdbcTemplate.class);
			assertThat(db.queryForList("select * from email_outbox order by id")).isEqualTo(mixed);
			EmailOutboxRepository outbox = first.getBean(EmailOutboxRepository.class);
			List<EmailOutbox> due = first.getBean(TransactionTemplate.class)
					.execute(status -> outbox.lockDue(Instant.now(), 20));
			assertThat(due).singleElement().satisfies(row -> {
				assertThat(row.getId()).isEqualTo(currentId);
				assertThat(row.getTemplateCode()).isEqualTo(EmailOutbox.AUTO_REVIEW_TEMPLATE);
				assertThat(row.getApprovedAt()).isNull();
				assertThat(row.getAttemptCount()).isZero();
			});
			assertThat(first.getBean(EmailOutboxWorker.class).processBatch()).isOne();
			verify(first.getBean(EmailSender.class)).send(argThat(mail -> mail.to().equals(recipient)
					&& mail.subject().startsWith("[BidPatch] 정정 후 서류 보완 필요 1건")));
			EmailOutbox sent = outbox.findById(currentId).orElseThrow();
			assertThat(sent.getStatus()).isEqualTo(EmailOutbox.Status.SENT);
			assertThat(sent.getAttemptCount()).isOne();
			assertThat(sent.getApprovedAt()).isNull();
			processed = db.queryForList("select * from email_outbox order by id");
			assertThat(processed).hasSize(14);
			assertThat(processed.subList(0, 13)).isEqualTo(mixed.subList(0, 13));
		}

		try (ConfigurableApplicationContext restart = boot()) {
			assertThat(restart.getBean(EmailOutboxSchemaMigration.class).migrate()).isFalse();
			verifyWorkerCannotSend(restart);
			assertThat(restart.getBean(JdbcTemplate.class).queryForList("select * from email_outbox order by id"))
					.isEqualTo(processed);
		}
	}

	private List<Map<String, Object>> queue(JdbcTemplate db) {
		return db.queryForList("""
				select id, user_id, template_code, dedup_key, recipient_email, subject, text_body,
				    status, attempt_count, next_attempt_at, locked_until, sent_at, created_at, updated_at
				from email_outbox order by id
				""");
	}

	private void verifyWorkerCannotSend(ConfigurableApplicationContext context) {
		assertThat(context.getBean(EmailOutboxWorker.class).processBatch()).isZero();
		verify(context.getBean(EmailSender.class), never()).send(any());
	}

	private ConfigurableApplicationContext boot() {
		return new SpringApplicationBuilder(BidPatchServerApplication.class, IsolatedBeans.class, AutoReviewFixture.class)
				.registerShutdownHook(false)
				.run("--spring.config.location=classpath:/application.properties",
						"--server.address=127.0.0.1", "--server.port=0",
						"--spring.jpa.hibernate.ddl-auto=update",
						"--spring.data.redis.host=" + REDIS.getHost(),
						"--spring.data.redis.port=" + REDIS.getMappedPort(6379),
						"--spring.data.redis.password=", "--spring.data.redis.ssl.enabled=false",
						"--BIDPATCH_STORAGE_ROOT=" + STORAGE, "--BIDPATCH_WEB_ORIGIN=http://localhost:5173",
						"--BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
						"--bidpatch.scheduling.enabled=false", "--bidpatch.mail.enabled=false");
	}

	/** 직접 등록하는 설정이다. 개발용 DB 연결 문자열이나 SMTP 계정을 사용하지 않는다. */
	static class IsolatedBeans {
		@Bean
		DataSource dataSource() {
			String url = "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/" + SCHEMA
					+ "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true";
			return new DriverManagerDataSource(url, "cp9_app", PASSWORD);
		}

		@Bean
		@Primary
		EmailSender upgradeTestSender() {
			return mock(EmailSender.class);
		}
	}
}
