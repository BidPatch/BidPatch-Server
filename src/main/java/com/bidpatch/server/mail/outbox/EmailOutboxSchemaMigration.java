package com.bidpatch.server.mail.outbox;

import jakarta.annotation.PostConstruct;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Hibernate의 update는 기존 ENUM과 CHECK를 모두 확장해 주지 않는다.
 * 스케줄러 시작 전에 같은 MySQL 연결에서 검사·갱신·재검사하고 실패 시 기동을 중단한다.
 */
@Component
@DependsOn("entityManagerFactory")
@RequiredArgsConstructor
class EmailOutboxSchemaMigration {

	private static final String LOCK = "concat('bp_mail_', left(database(), 48))";
	private static final List<String> STATUSES = Arrays.stream(EmailOutbox.Status.values()).map(Enum::name).toList();
	private static final Pattern STATUS_COLUMN = Pattern.compile("(?i)\\bstatus\\b");
	private static final Pattern STATUS_CHECK = Pattern.compile("(?i)status\\s+in\\s*\\(([^()]*)\\)");
	private final JdbcTemplate jdbc;

	@PostConstruct
	void initialize() {
		migrate();
	}

	boolean migrate() {
		return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection -> {
			if (!"MySQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) {
				throw new IllegalStateException("email_outbox 스키마 확인에 MySQL이 필요합니다.");
			}
			try (Statement statement = connection.createStatement()) {
				requireLock(statement, "get_lock(" + LOCK + ", 30)");
				try {
					List<String> changes = inspect(connection);
					if (changes.isEmpty()) {
						return false;
					}
					// 한 ALTER로 교체한다. 새 제약 적용이 실패해도 기존 제약을 먼저 잃지 않는다.
					statement.execute("alter table email_outbox " + String.join(", ", changes));
					if (!inspect(connection).isEmpty()) {
						throw invalidSchema();
					}
					return true;
				} finally {
					requireLock(statement, "release_lock(" + LOCK + ")");
				}
			}
		}));
	}

	private static void requireLock(Statement statement, String expression) throws SQLException {
		try (ResultSet result = statement.executeQuery("select " + expression)) {
			if (!result.next() || result.getInt(1) != 1) {
				throw new IllegalStateException("email_outbox 스키마 변경 잠금을 확인하지 못했습니다.");
			}
		}
	}

	private static List<String> inspect(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.executeQuery("""
					select approved_at, rejected_at, cancelled_at, simulated, revision
					from email_outbox where 1 = 0
					""").close();
			Column column;
			try (ResultSet result = statement.executeQuery("""
					select data_type, column_type, character_maximum_length, is_nullable, column_default,
					       character_set_name, collation_name, extra, column_comment
					from information_schema.columns
					where table_schema = database() and table_name = 'email_outbox' and column_name = 'status'
					""")) {
				if (!result.next()) {
					throw invalidSchema();
				}
				column = new Column(result.getString(1), result.getString(2), result.getInt(3),
						"YES".equals(result.getString(4)), result.getString(5), result.getString(6),
						result.getString(7), result.getString(8), result.getString(9));
			}
			List<Check> checks = new ArrayList<>();
			try (ResultSet result = statement.executeQuery("""
					select tc.constraint_name, cc.check_clause, tc.enforced
					from information_schema.table_constraints tc
					join information_schema.check_constraints cc
					  on cc.constraint_schema = tc.constraint_schema and cc.constraint_name = tc.constraint_name
					where tc.table_schema = database() and tc.table_name = 'email_outbox'
					  and tc.constraint_type = 'CHECK'
					""")) {
				while (result.next()) {
					checks.add(new Check(result.getString(1), result.getString(2), "YES".equals(result.getString(3))));
				}
			}
			return changes(column, checks);
		}
	}

	static List<String> changes(Column column, List<Check> checks) {
		List<String> changes = new ArrayList<>();
		boolean requiresCheck = "varchar".equals(column.type());
		if (requiresCheck) {
			if (column.length() < 16) {
				throw invalidSchema();
			}
		} else if ("enum".equals(column.type()) && column.declaration().startsWith("enum(")
				&& column.declaration().endsWith(")")) {
			Set<String> values = parseValues(column.declaration().substring(5, column.declaration().length() - 1));
			if (values.addAll(STATUSES)) {
				changes.add(column.expandEnum(values));
			}
		} else {
			throw invalidSchema();
		}

		boolean validCheck = false;
		for (Check check : checks) {
			String clause = check.clause().replace("`", "").replace("\\'", "'").strip();
			if (!STATUS_COLUMN.matcher(clause).find()) {
				continue;
			}
			while (clause.startsWith("(") && clause.endsWith(")")) {
				clause = clause.substring(1, clause.length() - 1).strip();
			}
			Matcher matcher = STATUS_CHECK.matcher(clause);
			if (!matcher.matches()) {
				throw invalidSchema();
			}
			Set<String> values = parseValues(matcher.group(1));
			if (check.enforced() && values.containsAll(STATUSES)) {
				validCheck = true;
			} else {
				changes.add("drop check `" + check.name().replace("`", "``") + "`");
				requiresCheck = true;
			}
		}
		if (requiresCheck && !validCheck) {
			changes.add("add constraint ck_email_outbox_status check (`status` in (" + quoted(STATUSES) + "))");
		}
		return changes;
	}

	private static Set<String> parseValues(String declaration) {
		Set<String> values = new LinkedHashSet<>();
		for (String literal : declaration.split(",", -1)) {
			String value = literal.strip().replaceFirst("^_[a-zA-Z0-9_]+(?=')", "");
			if (!value.matches("'[A-Z_]+'")) {
				throw invalidSchema();
			}
			String status = value.substring(1, value.length() - 1);
			if (!STATUSES.contains(status) || !values.add(status)) {
				throw invalidSchema();
			}
		}
		return values;
	}

	private static String quoted(java.util.Collection<String> values) {
		return values.stream().map(value -> "'" + value + "'").collect(Collectors.joining(","));
	}

	private static IllegalStateException invalidSchema() {
		return new IllegalStateException("email_outbox.status 자료형 또는 제약을 안전하게 확장할 수 없습니다.");
	}

	record Check(String name, String clause, boolean enforced) {
	}

	record Column(String type, String declaration, int length, boolean nullable, String defaultValue,
			String charset, String collation, String extra, String comment) {

		String expandEnum(Set<String> values) {
			if (!charset.matches("[a-zA-Z0-9_]+") || !collation.matches("[a-zA-Z0-9_]+")
					|| !extra.isBlank() || !comment.isBlank()
					|| (defaultValue != null && !values.contains(defaultValue))) {
				throw invalidSchema();
			}
			return "modify column `status` enum(" + quoted(values) + ") character set " + charset
					+ " collate " + collation + (nullable ? " null" : " not null")
					+ (defaultValue == null ? "" : " default '" + defaultValue + "'");
		}
	}
}
