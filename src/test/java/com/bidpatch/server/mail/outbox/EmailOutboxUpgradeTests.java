package com.bidpatch.server.mail.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.bidpatch.server.BidPatchServerApplication;
import com.bidpatch.server.cp9.Cp9Containers;
import com.bidpatch.server.mail.EmailSender;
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

/** 같은 폐기용 MySQL에서 Hibernate update와 기동 시 제약 변경을 함께 검증한다. */
class EmailOutboxUpgradeTests extends Cp9Containers {

	private static final String APPROVAL_COLUMNS = """
			select count(*) from information_schema.columns
			where table_schema = database() and table_name = 'email_outbox'
			and column_name in ('revision', 'simulated', 'approved_at', 'rejected_at', 'cancelled_at')
			""";

	@Test
	void upgradesPopulatedLegacyQueueAndRestartsWithoutReplayingUnapprovedMail() {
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

		List<Map<String, Object>> processed;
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
			assertThat(db.queryForObject("""
					select count(*) from email_outbox where status='SKIPPED' and last_error='MISSING_APPROVAL'
					and locked_until is null and approved_at is null and sent_at is null and revision=1
					and ((dedup_key='old-PENDING' and attempt_count=0) or (dedup_key='old-SENDING' and attempt_count=1))
					""", Integer.class)).isEqualTo(2);
			assertThat(db.queryForObject("""
					select count(*) from email_outbox where dedup_key='old-SENT'
					and status='SENT' and sent_at is not null and revision=0
					""", Integer.class)).isOne();
			processed = db.queryForList("select * from email_outbox order by id");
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
		return new SpringApplicationBuilder(BidPatchServerApplication.class, IsolatedBeans.class)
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
