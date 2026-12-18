package com.bidpatch.server.notification.domain;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Hibernate는 MySQL에서 {@code @Enumerated(STRING)} 열에 처음 테이블을 만들 때 CHECK 제약을 건다.
 * {@code ddl-auto=update}는 이 제약을 고치지 않으므로, 새 알림 종류를 추가하면 기존 DB에서 저장이 거부된다.
 * 기동할 때 {@code notifications.type}의 CHECK 제약이 현재 {@link NotificationType}을 모두 허용하지 않으면
 * 현재 목록으로 바꾼다. 이미 맞으면 아무것도 하지 않는다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class NotificationTypeConstraintMigration implements ApplicationRunner {

	static final String CONSTRAINT_NAME = "ck_notifications_type";
	private static final Logger log = LoggerFactory.getLogger(NotificationTypeConstraintMigration.class);

	private final DataSource dataSource;
	private final JdbcTemplate jdbc;

	public NotificationTypeConstraintMigration(DataSource dataSource, JdbcTemplate jdbc) {
		this.dataSource = dataSource;
		this.jdbc = jdbc;
	}

	@Override
	public void run(ApplicationArguments args) {
		try {
			if (!isMySql()) {
				return;
			}
			migrate();
		} catch (RuntimeException | java.sql.SQLException exception) {
			log.warn("notifications.type CHECK 제약을 확인하지 못했습니다", exception);
		}
	}

	/** 제약을 바꿨으면 {@code true}. */
	boolean migrate() {
		List<String> types = Arrays.stream(NotificationType.values()).map(Enum::name).toList();
		List<java.util.Map<String, Object>> checks = jdbc.queryForList("""
				select cc.constraint_name as name, cc.check_clause as clause
				from information_schema.table_constraints tc
				join information_schema.check_constraints cc
					on cc.constraint_schema = tc.constraint_schema and cc.constraint_name = tc.constraint_name
				where tc.table_schema = database() and tc.table_name = 'notifications'
					and tc.constraint_type = 'CHECK'
				""");
		boolean upToDate = false;
		boolean changed = false;
		for (java.util.Map<String, Object> check : checks) {
			String name = String.valueOf(check.get("name"));
			// MySQL은 check_clause의 따옴표를 \' 로 저장한다.
			String clause = String.valueOf(check.get("clause")).replace("\\'", "'");
			if (!clause.contains("`type`")) {
				continue;
			}
			boolean complete = types.stream().allMatch(type -> clause.contains("'" + type + "'"));
			if (complete && name.equals(CONSTRAINT_NAME)) {
				upToDate = true;
				continue;
			}
			if (!complete) {
				jdbc.execute("alter table notifications drop check `" + name.replace("`", "") + "`");
				changed = true;
				log.info("notifications.type의 오래된 CHECK 제약 {}를 지웠습니다", name);
			} else {
				upToDate = true;
			}
		}
		if (!upToDate) {
			String allowed = types.stream().map(type -> "'" + type + "'").collect(Collectors.joining(","));
			jdbc.execute("alter table notifications add constraint " + CONSTRAINT_NAME
					+ " check (`type` in (" + allowed + "))");
			log.info("notifications.type CHECK 제약을 현재 알림 종류 {}개로 맞췄습니다", types.size());
			changed = true;
		}
		return changed;
	}

	private boolean isMySql() throws java.sql.SQLException {
		try (Connection connection = dataSource.getConnection()) {
			DatabaseMetaData metaData = connection.getMetaData();
			return metaData.getDatabaseProductName().toLowerCase(java.util.Locale.ROOT).contains("mysql");
		}
	}
}
