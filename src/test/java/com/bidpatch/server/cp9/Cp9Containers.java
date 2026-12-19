package com.bidpatch.server.cp9;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The replay must never inherit a developer's application database or mail account. */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class Cp9Containers {
	protected static final String PASSWORD = UUID.randomUUID().toString();
	protected static final String SCHEMA = "cp9";
	protected static final Path STORAGE = tempStorage();

	@Container
	protected static final GenericContainer<?> MYSQL = new GenericContainer<>("mysql:8.4")
			.withEnv("MYSQL_DATABASE", SCHEMA)
			.withEnv("MYSQL_USER", "cp9_app")
			.withEnv("MYSQL_PASSWORD", PASSWORD)
			.withEnv("MYSQL_ROOT_PASSWORD", PASSWORD)
			.withExposedPorts(3306)
			.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));

	@Container
	protected static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
			.withExposedPorts(6379);

	private static Path tempStorage() {
		try {
			return Files.createTempDirectory("bidpatch-cp9-");
		} catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}

	@DynamicPropertySource
	static void isolated(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> "jdbc:mysql://" + MYSQL.getHost() + ":"
				+ MYSQL.getMappedPort(3306) + "/" + SCHEMA
				+ "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true");
		registry.add("spring.datasource.username", () -> "cp9_app");
		registry.add("spring.datasource.password", () -> PASSWORD);
		registry.add("spring.data.redis.host", REDIS::getHost);
		registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
		registry.add("bidpatch.scheduling.enabled", () -> false);
		registry.add("bidpatch.mail.enabled", () -> false);
		registry.add("BIDPATCH_STORAGE_ROOT", STORAGE::toString);
		registry.add("BIDPATCH_JWT_SECRET", () -> "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
		registry.add("BIDPATCH_WEB_ORIGIN", () -> "http://localhost:5173");
	}
}
