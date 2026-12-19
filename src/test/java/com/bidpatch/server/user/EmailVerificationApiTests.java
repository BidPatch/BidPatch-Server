package com.bidpatch.server.user;

import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.exception.EmailDeliveryException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"BIDPATCH_WEB_ORIGIN=https://email-verification.bidpatch.test"
})
class EmailVerificationApiTests {

	private static final String PASSWORD = "Verify-123";

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@DynamicPropertySource
	static void redisProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
	}

	private final HttpClient http = HttpClient.newHttpClient();
	private final List<String> createdEmails = new ArrayList<>();

	@LocalServerPort
	int port;

	@Autowired
	ObjectMapper json;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	StringRedisTemplate redisTemplate;

	@MockitoBean
	EmailSender emailSender;

	@AfterEach
	void cleanUp() {
		for (String email : createdEmails) {
			jdbc.update("delete from users where email = ?", email);
		}
		Set<String> keys = redisTemplate.keys("bidpatch:*");
		if (keys != null && !keys.isEmpty()) {
			redisTemplate.delete(keys);
		}
	}

	@Test
	void verifiesEmailAndSignsUpWithVerifiedTimestamp() throws Exception {
		String email = newEmail();
		Instant before = Instant.now();

		HttpResponse<String> requested = requestCode(email.toUpperCase(java.util.Locale.ROOT));

		assertThat(requested.statusCode()).isEqualTo(202);
		assertThat(requested.headers().firstValue("Cache-Control")).hasValue("no-store");
		JsonNode sent = json.readTree(requested.body());
		assertThat(sent.path("email").stringValue()).isEqualTo(email);
		assertThat(Instant.parse(sent.path("expiresAt").stringValue())).isAfter(before.plusSeconds(590));
		assertThat(Instant.parse(sent.path("resendAvailableAt").stringValue())).isAfter(before.plusSeconds(50));

		HttpResponse<String> verified = verify(email, EmailVerificationTestSupport.lastCodeSentTo(emailSender, email));

		assertThat(verified.statusCode()).isEqualTo(200);
		JsonNode tokenBody = json.readTree(verified.body());
		String token = tokenBody.path("verificationToken").stringValue();
		assertThat(token).isNotBlank();
		assertThat(Instant.parse(tokenBody.path("expiresAt").stringValue())).isAfter(before.plusSeconds(1790));

		HttpResponse<String> signup = signup(email, token);

		assertThat(signup.statusCode()).isEqualTo(201);
		assertThat(json.readTree(signup.body()).path("user").path("emailVerifiedAt").stringValue()).isNotBlank();
		assertThat(jdbc.queryForObject("select email_verified_at is not null from users where email = ?",
				Boolean.class, email)).isTrue();
		assertThat(redisTemplate.keys("bidpatch:email-verified:*")).isEmpty();

		HttpResponse<String> login = send("/auth/login", "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}");
		String access = json.readTree(login.body()).path("accessToken").stringValue();
		HttpResponse<String> me = http.send(HttpRequest.newBuilder(uri("/users/me"))
				.header("Authorization", "Bearer " + access).GET().build(), HttpResponse.BodyHandlers.ofString());
		assertThat(json.readTree(me.body()).path("user").path("emailVerifiedAt").stringValue()).isNotBlank();
	}

	@Test
	void requiresMatchingVerificationTokenForSignup() throws Exception {
		String email = newEmail();
		String otherEmail = newEmail();
		requestCode(otherEmail);
		String otherToken = json.readTree(verify(otherEmail,
				EmailVerificationTestSupport.lastCodeSentTo(emailSender, otherEmail)).body())
				.path("verificationToken").stringValue();

		HttpResponse<String> withoutToken = send("/auth/signup",
				"{\"name\":\"테스트\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}");
		HttpResponse<String> withOtherToken = signup(email, otherToken);

		assertProblem(withoutToken, 400, "EMAIL_VERIFICATION_REQUIRED");
		assertProblem(withOtherToken, 400, "EMAIL_VERIFICATION_REQUIRED");
		assertThat(jdbc.queryForObject("select count(*) from users where email = ?", Integer.class, email)).isZero();
	}

	@Test
	void reportsMismatchExpiryAndAttemptLimit() throws Exception {
		String email = newEmail();
		requestCode(email);
		String code = EmailVerificationTestSupport.lastCodeSentTo(emailSender, email);
		String wrong = code.equals("000000") ? "000001" : "000000";

		HttpResponse<String> malformed = verify(email, "12ab56");
		HttpResponse<String> firstMiss = verify(email, wrong);

		assertProblem(malformed, 400, "INVALID_REQUEST");
		assertProblem(firstMiss, 400, "EMAIL_VERIFICATION_CODE_MISMATCH");
		assertThat(json.readTree(firstMiss.body()).path("remainingAttempts").intValue()).isEqualTo(4);
		for (int miss = 0; miss < 3; miss++) {
			assertProblem(verify(email, wrong), 400, "EMAIL_VERIFICATION_CODE_MISMATCH");
		}
		assertProblem(verify(email, wrong), 429, "EMAIL_VERIFICATION_ATTEMPTS_EXCEEDED");
		assertProblem(verify(email, code), 410, "EMAIL_VERIFICATION_EXPIRED");
	}

	@Test
	void limitsResendAndRejectsRegisteredEmail() throws Exception {
		String email = newEmail();
		assertThat(requestCode(email).statusCode()).isEqualTo(202);

		HttpResponse<String> resend = requestCode(email);

		assertProblem(resend, 429, "RATE_LIMIT_EXCEEDED");
		assertThat(resend.headers().firstValue("Retry-After")).isPresent();

		jdbc.update("insert into users (name, email, password_hash) values (?, ?, ?)", "기존", email, "test-hash");

		assertProblem(requestCode(email), 409, "EMAIL_ALREADY_EXISTS");
	}

	@Test
	void reportsDeliveryFailureAndAllowsImmediateRetry() throws Exception {
		String email = newEmail();
		doThrow(new EmailDeliveryException("SMTP unavailable", new RuntimeException("refused")))
				.when(emailSender).send(any(EmailMessage.class));

		assertProblem(requestCode(email), 503, "MAIL_DELIVERY_FAILED");

		doNothing().when(emailSender).send(any(EmailMessage.class));

		assertThat(requestCode(email).statusCode()).isEqualTo(202);
	}

	private String newEmail() {
		String email = "verify-" + UUID.randomUUID() + "@example.test";
		createdEmails.add(email);
		return email;
	}

	private HttpResponse<String> requestCode(String email) throws Exception {
		return send("/auth/email-verifications", "{\"email\":\"" + email + "\"}");
	}

	private HttpResponse<String> verify(String email, String code) throws Exception {
		return send("/auth/email-verifications/verify", "{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
	}

	private HttpResponse<String> signup(String email, String token) throws Exception {
		return send("/auth/signup", "{\"name\":\"테스트\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD
				+ "\",\"verificationToken\":\"" + token + "\"}");
	}

	private HttpResponse<String> send(String path, String body) throws Exception {
		return http.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + "/api/v1" + path);
	}

	private void assertProblem(HttpResponse<String> response, int status, String code) {
		assertThat(response.statusCode()).isEqualTo(status);
		assertThat(json.readTree(response.body()).path("code").stringValue()).isEqualTo(code);
	}
}
