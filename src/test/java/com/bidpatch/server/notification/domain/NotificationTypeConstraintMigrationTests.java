package com.bidpatch.server.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
class NotificationTypeConstraintMigrationTests {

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
	NotificationTypeConstraintMigration migration;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void replacesStaleTypeCheckAndIsIdempotent() {
		for (String name : typeCheckNames()) {
			jdbc.execute("alter table notifications drop check `" + name + "`");
		}
		jdbc.execute("alter table notifications add constraint notifications_chk_legacy "
				+ "check (`type` in ('CHECKLIST_READY','CHECKLIST_FAILED','REVISION_READY','REVISION_FAILED',"
				+ "'REVIEW_READY','AUTO_REVIEW_READY','AUTO_REVIEW_ACTION_REQUIRED','REVIEW_FAILED','COLLECTION_FAILED'))");

		assertThat(migration.migrate()).isTrue();
		assertThat(migration.migrate()).isFalse();

		assertThat(typeCheckNames()).containsExactly(NotificationTypeConstraintMigration.CONSTRAINT_NAME);
		String clause = jdbc.queryForObject(
				"select check_clause from information_schema.check_constraints "
						+ "where constraint_schema = database() and constraint_name = ?",
				String.class, NotificationTypeConstraintMigration.CONSTRAINT_NAME);
		assertThat(clause).contains("DEADLINE_APPROACHING", "COLLECTION_FAILED");
	}

	private List<String> typeCheckNames() {
		return jdbc.queryForList("""
				select cc.constraint_name from information_schema.table_constraints tc
				join information_schema.check_constraints cc
					on cc.constraint_schema = tc.constraint_schema and cc.constraint_name = tc.constraint_name
				where tc.table_schema = database() and tc.table_name = 'notifications'
					and cc.check_clause like '%`type`%'
				""", String.class);
	}
}
