package com.bidpatch.server.notice.g2b;

import com.bidpatch.server.cp9.Cp9Containers;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.Container;

/** Separate opt-in child. No developer DB, SMTP, model proxy, LangSmith or manifest environment. */
final class Cp9LiveAgent extends Cp9Containers implements AutoCloseable {
	private Process process;

	void start(int port, String token, DataSource dataSource, Path work) throws Exception {
		if (!"once".equals(System.getProperty("cp9.allowPaid")) || !Boolean.getBoolean("cp9.live")
				|| !List.of("localhost", "127.0.0.1").contains(MYSQL.getHost())) {
			throw new IllegalStateException("로컬 격리 환경에서만 실행할 수 있습니다.");
		}
		new ResourceDatabasePopulator(new ClassPathResource("db/ai-read-views-v1.sql")).execute(dataSource);
		String readerPassword = UUID.randomUUID().toString();
		StringBuilder sql = new StringBuilder("CREATE USER 'cp9_reader'@'%' IDENTIFIED BY '")
				.append(readerPassword).append("';");
		for (String view : List.of("notice_versions", "notice_attachments", "checklists", "checklist_items",
				"reviews", "review_documents")) {
			sql.append("GRANT SELECT ON cp9.ai_").append(view).append("_v1 TO 'cp9_reader'@'%';");
		}
		Container.ExecResult permissions = MYSQL.execInContainer("sh", "-c",
				"MYSQL_PWD=\"$MYSQL_ROOT_PASSWORD\" mysql -uroot -e \"$1\"", "cp9", sql.toString());
		if (permissions.getExitCode() != 0) throw new IllegalStateException("읽기 뷰 권한 부여 실패");
		Path parent = Path.of(System.getProperty("cp9.agent")).toRealPath();
		Files.createDirectories(work.getParent());
		Files.createDirectory(work);
		ProcessBuilder command = new ProcessBuilder(System.getProperty("cp9.python"), "-B", "-m", "agent.cp9",
				"serve", "--port", Integer.toString(port), "--private", work.resolve("agent").toString());
		command.directory(parent.toFile());
		Map<String, String> env = command.environment();
		env.clear();
		for (String name : List.of("PATH", "HOME", "LANG", "TMPDIR", "OPENAI_API_KEY", "BIDPATCH_MODEL")) {
			if (System.getenv(name) != null) env.put(name, System.getenv(name));
		}
		env.put("CP9_PAID", "once");
		env.put("BIDPATCH_MYSQL_HOST", MYSQL.getHost());
		env.put("BIDPATCH_MYSQL_PORT", String.valueOf(MYSQL.getMappedPort(3306)));
		env.put("BIDPATCH_MYSQL_DATABASE", SCHEMA);
		env.put("BIDPATCH_MYSQL_USER", "cp9_reader");
		env.put("BIDPATCH_MYSQL_PASSWORD", readerPassword);
		env.put("BIDPATCH_DOCUMENT_ROOT", STORAGE.toString());
		env.put("BIDPATCH_INPUT_SOURCE", "mysql");
		env.put("BIDPATCH_AGENT_SERVICE_TOKEN", token);
		command.redirectErrorStream(true).redirectOutput(work.resolve("agent.log").toFile());
		process = command.start();
		Instant deadline = Instant.now().plusSeconds(90);
		while (process.isAlive() && Instant.now().isBefore(deadline)) {
			try (Socket socket = new Socket()) {
				socket.connect(new InetSocketAddress("127.0.0.1", port), 250);
				return;
			} catch (IOException waiting) {
				Thread.sleep(300);
			}
		}
		throw new IllegalStateException("격리 Agent 시작 실패, 비공개 실행 로그 확인 필요");
	}

	@Override public void close() throws InterruptedException {
		if (process != null) {
			process.destroy();
			if (!process.waitFor(Duration.ofSeconds(20).toMillis(), TimeUnit.MILLISECONDS)) {
				process.descendants().forEach(ProcessHandle::destroyForcibly);
				process.destroyForcibly();
				throw new IllegalStateException("Agent 종료 시간 초과");
			}
		}
	}
}
