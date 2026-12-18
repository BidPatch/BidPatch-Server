package com.bidpatch.server.user;

import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import com.bidpatch.server.user.web.AuthCookieSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"BIDPATCH_WEB_ORIGIN=https://bidpatch.test"
})
class AccountApiTests {
	private static final String ORIGIN = "https://bidpatch.test";
	private final HttpClient http = HttpClient.newHttpClient();

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@DynamicPropertySource
	static void redisProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
	}

	@LocalServerPort
	int port;

	@Autowired
	ObjectMapper json;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	StringRedisTemplate redisTemplate;

	@Autowired
	UserRepository userRepository;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	TransactionTemplate transactions;

	@MockitoBean
	EmailSender emailSender;

	@Autowired
	DataSource dataSource;

	@Test
	void authenticatesRefreshesAndRevokesTokensByAccount() throws Exception {
		String email = UUID.randomUUID() + "@example.test";
		String password = "Test-123";
		String login = """
				{"email":"%s","password":"%s"}
				""".formatted(email, password);
		String redisKey = null;
		try {
			HttpResponse<String> tooShort = send("/auth/signup", "POST", """
					{"name":"테스트","email":"%s","password":"Test-12"}
					""".formatted(email), null, null);
			assertThat(tooShort.statusCode()).isEqualTo(400);
			assertThat(json.readTree(tooShort.body()).path("code").stringValue()).isEqualTo("INVALID_REQUEST");

			String verificationToken = verificationToken(email);
			HttpResponse<String> signup = send("/auth/signup", "POST", """
					{"name":"테스트","email":" %s ","password":"%s","verificationToken":"%s"}
					""".formatted(email.toUpperCase(java.util.Locale.ROOT), password, verificationToken), null, null);
			assertThat(signup.statusCode()).isEqualTo(201);
			JsonNode signedUpUser = json.readTree(signup.body()).path("user");
			String id = signedUpUser.path("id").stringValue();
			assertThat(id).isNotBlank();
			redisKey = "bidpatch:auth:" + id;
			assertThat(signedUpUser.path("name").stringValue()).isEqualTo("테스트");
			assertThat(signedUpUser.path("email").stringValue()).isEqualTo(email);
			assertThat(signedUpUser.path("emailVerifiedAt").stringValue()).isNotBlank();
			assertThat(signedUpUser.path("emailNotificationsEnabled").booleanValue()).isTrue();

			HttpResponse<String> duplicate = send("/auth/signup", "POST",
					"{\"name\":\"dup\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}",
					null, null);
			assertThat(duplicate.statusCode()).isEqualTo(409);
			for (int attempt = 0; attempt < 31; attempt++) {
				HttpResponse<String> deniedLogin = send("/auth/login", "POST",
						login.replace(password, "wrong password"), null, null);
				assertThat(deniedLogin.statusCode()).isEqualTo(401);
				assertThat(json.readTree(deniedLogin.body()).path("code").stringValue())
						.isEqualTo("INVALID_CREDENTIALS");
			}

			HttpResponse<String> signedIn = send("/auth/login", "POST", login, null, ORIGIN);
			assertThat(signedIn.statusCode()).isEqualTo(200);
			assertThat(signedIn.headers().firstValue("Set-Cookie")).isEmpty();
			assertThat(signedIn.headers().firstValue("Cache-Control")).hasValue("no-store");
			JsonNode tokens = json.readTree(signedIn.body());
			String oldAccess = tokens.path("accessToken").stringValue();
			String oldRefresh = tokens.path("refreshToken").stringValue();
			assertThat(oldAccess.split("\\.")).hasSize(3);
			assertThat(oldRefresh.split("\\.")).hasSize(3);
			assertThat(tokens.has("user")).isFalse();
			assertThat(Instant.parse(tokens.path("expiresAt").stringValue())).isAfter(Instant.now());
			assertThat(json.readTree(me(oldAccess).body()).path("user")).isEqualTo(signedUpUser);
			assertThat(me(null).statusCode()).isEqualTo(401);
			assertThat(me(oldAccess + "broken").statusCode()).isEqualTo(401);
			assertThat(me(oldRefresh).statusCode()).isEqualTo(401);
			assertThat(refresh(oldAccess).statusCode()).isEqualTo(401);
			assertThat(refresh(oldRefresh + "broken").statusCode()).isEqualTo(401);
			assertThat(send("/auth/refresh", "POST", "{}", null, null).statusCode()).isEqualTo(400);
			assertThat(send("/auth/refresh", "POST", refreshBody(oldRefresh), null, "https://evil.test")
					.statusCode()).isEqualTo(403);

			HttpResponse<String> refreshed = refresh(oldRefresh);
			assertThat(refreshed.statusCode()).isEqualTo(200);
			assertThat(refreshed.headers().firstValue("Cache-Control")).hasValue("no-store");
			assertThat(json.readTree(refreshed.body()).has("refreshToken")).isFalse();
			assertThat(access(refreshed)).isNotEqualTo(oldAccess);
			assertThat(me(access(refreshed)).statusCode()).isEqualTo(200);
			assertThat(refresh(oldRefresh).statusCode()).isEqualTo(200);

			HttpResponse<String> signedInAgain = send("/auth/login", "POST", login, null, null);
			assertThat(signedInAgain.statusCode()).isEqualTo(200);
			String newAccess = access(signedInAgain);
			String newRefresh = json.readTree(signedInAgain.body()).path("refreshToken").stringValue();
			assertThat(refresh(oldRefresh).statusCode()).isEqualTo(401);
			assertThat(refresh(newRefresh).statusCode()).isEqualTo(200);
			assertThat(me(oldAccess).statusCode()).isEqualTo(200);
			assertThat(send("/auth/logout", "POST", null, null, null).statusCode()).isEqualTo(401);
			assertThat(send("/auth/logout", "POST", null, newAccess, null).statusCode()).isEqualTo(204);
			assertThat(me(newAccess).statusCode()).isEqualTo(401);
			assertThat(me(oldAccess).statusCode()).isEqualTo(401);
			assertThat(refresh(newRefresh).statusCode()).isEqualTo(401);

			HttpResponse<String> afterLogout = send("/auth/login", "POST", login, null, null);
			assertThat(afterLogout.statusCode()).isEqualTo(200);
			assertThat(me(access(afterLogout)).statusCode()).isEqualTo(200);
			assertThat(me(oldAccess).statusCode()).isEqualTo(401);
			redisTemplate.delete(redisKey);
			assertThat(me(access(afterLogout)).statusCode()).isEqualTo(401);

			// Signup still counts attempts from this client independently of login.
			String signupRetry = "{\"name\":\"dup\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
			assertThat(send("/auth/signup", "POST", signupRetry, null, null).statusCode()).isEqualTo(409);
			assertThat(send("/auth/signup", "POST", signupRetry, null, null).statusCode()).isEqualTo(409);
			HttpResponse<String> limitedSignup = send("/auth/signup", "POST", signupRetry, null, null);
			assertThat(limitedSignup.statusCode()).isEqualTo(429);
			assertThat(limitedSignup.headers().firstValue("Retry-After")).isPresent();
		} finally {
			if (redisKey != null) {
				redisTemplate.delete(redisKey);
			}
			jdbc.update("delete from users where email = ?", email);
		}
	}

	@Test
	void backfillMarksLegacyAccountsAsVerifiedWithoutChangingVerifiedOnes() {
		Instant verifiedAt = Instant.parse("2026-12-01T00:00:00Z");
		transactions.executeWithoutResult(status -> {
			status.setRollbackOnly();
			User legacy = userRepository.saveAndFlush(new User("기존", UUID.randomUUID() + "@example.test", "test-hash"));
			User verified = userRepository.saveAndFlush(
					new User("인증", UUID.randomUUID() + "@example.test", "test-hash", verifiedAt));

			ResourceDatabasePopulator backfill = new ResourceDatabasePopulator(
					new ClassPathResource("db/email-verification-backfill-v1.sql"));
			backfill.execute(dataSource);

			LocalDateTime legacyVerifiedAt = jdbc.queryForObject("SELECT email_verified_at FROM users WHERE id = ?",
					LocalDateTime.class, legacy.getId());
			LocalDateTime keptVerifiedAt = jdbc.queryForObject("SELECT email_verified_at FROM users WHERE id = ?",
					LocalDateTime.class, verified.getId());
			assertThat(legacyVerifiedAt).isNotNull();
			assertThat(keptVerifiedAt).isEqualTo(LocalDateTime.ofInstant(verifiedAt, ZoneOffset.UTC));
		});
	}

	@Test
	void authenticatesRefreshesAndLogsOutWithWebRefreshCookie() throws Exception {
		String email = UUID.randomUUID() + "@example.test";
		String password = "Test-123";
		String login = """
				{"email":"%s","password":"%s"}
				""".formatted(email, password);
		User savedUser = userRepository.saveAndFlush(new User("웹테스트", email, passwordEncoder.encode(password)));
		String redisKey = "bidpatch:auth:" + savedUser.getId();
		try {
			// Preflight allows X-BidPatch-Client header and credentials for allowed web origin.
			HttpRequest preflightRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/refresh"))
					.method("OPTIONS", HttpRequest.BodyPublishers.noBody())
					.header("Origin", ORIGIN)
					.header("Access-Control-Request-Method", "POST")
					.header("Access-Control-Request-Headers", AuthCookieSupport.CLIENT_HEADER)
					.build();
			HttpResponse<String> preflight = http.send(preflightRequest, HttpResponse.BodyHandlers.ofString());
			assertThat(preflight.statusCode()).isEqualTo(200);
			assertThat(preflight.headers().firstValue("Access-Control-Allow-Credentials")).hasValue("true");
			assertThat(preflight.headers().firstValue("Access-Control-Allow-Headers").orElse(""))
					.contains(AuthCookieSupport.CLIENT_HEADER);

			// Web login rejects missing or disallowed origin, and rejects unknown client header values.
			HttpResponse<String> missingOriginLogin = sendWeb("/auth/login", "POST", login, null, null, null);
			assertThat(missingOriginLogin.statusCode()).isEqualTo(403);
			assertThat(json.readTree(missingOriginLogin.body()).path("code").stringValue()).isEqualTo("FORBIDDEN");
			assertThat(sendWeb("/auth/login", "POST", login, null, "https://evil.test", null).statusCode()).isEqualTo(403);
			assertThat(send("/auth/login", "POST", login, null, ORIGIN, "mobile", null).statusCode()).isEqualTo(400);

			// Web login sets HttpOnly SameSite=Lax cookie and omits refreshToken from JSON body.
			HttpResponse<String> signedIn = sendWeb("/auth/login", "POST", login, null, ORIGIN, null);
			assertThat(signedIn.statusCode()).isEqualTo(200);
			assertThat(signedIn.headers().firstValue("Cache-Control")).hasValue("no-store");
			String setCookie = signedIn.headers().firstValue("Set-Cookie").orElse("");
			assertThat(setCookie)
					.contains(AuthCookieSupport.REFRESH_COOKIE_NAME + "=")
					.contains("HttpOnly")
					.contains("SameSite=Lax")
					.contains("Path=/api/v1/auth")
					.contains("Max-Age=604800")
					.doesNotContain("Secure");
			String cookieHeader = extractCookiePair(setCookie);
			JsonNode loginBody = json.readTree(signedIn.body());
			String firstAccess = loginBody.path("accessToken").stringValue();
			assertThat(firstAccess.split("\\.")).hasSize(3);
			assertThat(loginBody.has("refreshToken")).isFalse();
			assertThat(Instant.parse(loginBody.path("expiresAt").stringValue())).isAfter(Instant.now());
			assertThat(me(firstAccess).statusCode()).isEqualTo(200);

			// Cookie without X-BidPatch-Client: web header is ignored (JSON body required -> 400).
			assertThat(send("/auth/refresh", "POST", null, null, ORIGIN, null, cookieHeader).statusCode()).isEqualTo(400);

			// Web refresh requires allowed Origin.
			assertThat(sendWeb("/auth/refresh", "POST", null, null, null, cookieHeader).statusCode()).isEqualTo(403);
			assertThat(sendWeb("/auth/refresh", "POST", null, null, "https://evil.test", cookieHeader).statusCode())
					.isEqualTo(403);

			// Web refresh without cookie returns 401 without clearing header.
			HttpResponse<String> noCookieRefresh = sendWeb("/auth/refresh", "POST", null, null, ORIGIN, null);
			assertThat(noCookieRefresh.statusCode()).isEqualTo(401);
			assertThat(json.readTree(noCookieRefresh.body()).path("code").stringValue()).isEqualTo("AUTH_REQUIRED");
			assertThat(noCookieRefresh.headers().firstValue("Set-Cookie")).isEmpty();

			// Web refresh with invalid or blank cookie returns 401 and clears dead cookie.
			HttpResponse<String> brokenCookieRefresh = sendWeb("/auth/refresh", "POST", null, null, ORIGIN,
					AuthCookieSupport.REFRESH_COOKIE_NAME + "=broken-token");
			assertThat(brokenCookieRefresh.statusCode()).isEqualTo(401);
			assertThat(brokenCookieRefresh.headers().firstValue("Set-Cookie").orElse(""))
					.contains(AuthCookieSupport.REFRESH_COOKIE_NAME + "=")
					.contains("Max-Age=0");
			HttpResponse<String> blankCookieRefresh = sendWeb("/auth/refresh", "POST", null, null, ORIGIN,
					AuthCookieSupport.REFRESH_COOKIE_NAME + "=");
			assertThat(blankCookieRefresh.statusCode()).isEqualTo(401);
			assertThat(blankCookieRefresh.headers().firstValue("Set-Cookie").orElse("")).contains("Max-Age=0");

			// Valid web refresh with empty body issues a fresh access token.
			HttpResponse<String> refreshed = sendWeb("/auth/refresh", "POST", null, null, ORIGIN, cookieHeader);
			assertThat(refreshed.statusCode()).isEqualTo(200);
			assertThat(refreshed.headers().firstValue("Cache-Control")).hasValue("no-store");
			assertThat(refreshed.headers().firstValue("Set-Cookie")).isEmpty();
			JsonNode refreshedBody = json.readTree(refreshed.body());
			String refreshedAccess = refreshedBody.path("accessToken").stringValue();
			assertThat(refreshedBody.has("refreshToken")).isFalse();
			assertThat(refreshedAccess).isNotEqualTo(firstAccess);
			assertThat(me(refreshedAccess).statusCode()).isEqualTo(200);

			// Web logout requires Bearer auth and allowed Origin before revoking Redis state.
			assertThat(sendWeb("/auth/logout", "POST", null, null, ORIGIN, cookieHeader).statusCode()).isEqualTo(401);
			assertThat(sendWeb("/auth/logout", "POST", null, refreshedAccess, null, cookieHeader).statusCode())
					.isEqualTo(403);
			assertThat(sendWeb("/auth/logout", "POST", null, refreshedAccess, "https://evil.test", cookieHeader)
					.statusCode()).isEqualTo(403);
			assertThat(me(refreshedAccess).statusCode()).isEqualTo(200);

			// Valid web logout revokes Redis session and clears refresh cookie.
			HttpResponse<String> loggedOut = sendWeb("/auth/logout", "POST", null, refreshedAccess, ORIGIN, cookieHeader);
			assertThat(loggedOut.statusCode()).isEqualTo(204);
			assertThat(loggedOut.headers().firstValue("Cache-Control")).hasValue("no-store");
			assertThat(loggedOut.headers().firstValue("Set-Cookie").orElse(""))
					.contains(AuthCookieSupport.REFRESH_COOKIE_NAME + "=")
					.contains("Max-Age=0")
					.contains("HttpOnly")
					.contains("Path=/api/v1/auth");
			assertThat(me(refreshedAccess).statusCode()).isEqualTo(401);

			// Refresh with revoked cookie returns 401 and clears the cookie.
			HttpResponse<String> revokedRefresh = sendWeb("/auth/refresh", "POST", null, null, ORIGIN, cookieHeader);
			assertThat(revokedRefresh.statusCode()).isEqualTo(401);
			assertThat(revokedRefresh.headers().firstValue("Set-Cookie").orElse("")).contains("Max-Age=0");
		} finally {
			redisTemplate.delete(redisKey);
			jdbc.update("delete from users where email = ?", email);
		}
	}

	@Test
	void updatesEmailNotificationPreferenceForSignedInUser() throws Exception {
		String email = UUID.randomUUID() + "@example.test";
		String password = "Test-123";
		// 가입 IP 제한(10분 5회)을 다른 테스트와 나눠 쓰지 않도록 계정을 직접 만든다.
		User saved = userRepository.saveAndFlush(new User("알림", email, passwordEncoder.encode(password),
				Instant.parse("2026-12-18T00:00:00Z")));
		String id = saved.getId().toString();
		try {
			HttpResponse<String> login = send("/auth/login", "POST", """
					{"email":"%s","password":"%s"}
					""".formatted(email, password), null, null);
			String access = access(login);

			HttpResponse<String> off = send("/users/me/notification-preferences", "PATCH",
					"{\"emailNotificationsEnabled\":false}", access, null);
			assertThat(off.statusCode()).isEqualTo(200);
			assertThat(off.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
			assertThat(json.readTree(off.body()).path("user").path("emailNotificationsEnabled").booleanValue()).isFalse();
			assertThat(json.readTree(me(access).body()).path("user").path("emailNotificationsEnabled").booleanValue())
					.isFalse();

			HttpResponse<String> missing = send("/users/me/notification-preferences", "PATCH", "{}", access, null);
			assertThat(missing.statusCode()).isEqualTo(400);
			assertThat(json.readTree(missing.body()).path("code").stringValue()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> on = send("/users/me/notification-preferences", "PATCH",
					"{\"emailNotificationsEnabled\":true}", access, null);
			assertThat(json.readTree(on.body()).path("user").path("emailNotificationsEnabled").booleanValue()).isTrue();

			HttpResponse<String> anonymous = send("/users/me/notification-preferences", "PATCH",
					"{\"emailNotificationsEnabled\":false}", null, null);
			assertThat(anonymous.statusCode()).isEqualTo(401);
		} finally {
			userRepository.deleteById(Long.valueOf(id));
			redisTemplate.delete("bidpatch:auth:" + id);
		}
	}

	@Test
	void legacyRowsInsertedWithoutPreferenceDefaultToEnabled() {
		transactions.executeWithoutResult(status -> {
			status.setRollbackOnly();
			String email = UUID.randomUUID() + "@example.test";
			jdbc.update("INSERT INTO users (name, email, password_hash) VALUES (?, ?, ?)", "기존", email, "test-hash");
			Boolean enabled = jdbc.queryForObject("SELECT email_notifications_enabled FROM users WHERE email = ?",
					Boolean.class, email);
			assertThat(enabled).isTrue();
		});
	}

	private String extractCookiePair(String setCookie) {
		int separator = setCookie.indexOf(';');
		return separator >= 0 ? setCookie.substring(0, separator) : setCookie;
	}

	private HttpResponse<String> sendWeb(String path, String method, String body, String token, String origin,
			String cookie) throws Exception {
		return send(path, method, body, token, origin, AuthCookieSupport.WEB_CLIENT_VALUE, cookie);
	}

	private String verificationToken(String email) throws Exception {
		HttpResponse<String> requested = send("/auth/email-verifications", "POST",
				"{\"email\":\"" + email + "\"}", null, null);
		assertThat(requested.statusCode()).isEqualTo(202);
		String code = EmailVerificationTestSupport.lastCodeSentTo(emailSender, email);
		HttpResponse<String> verified = send("/auth/email-verifications/verify", "POST",
				"{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}", null, null);
		assertThat(verified.statusCode()).isEqualTo(200);
		return json.readTree(verified.body()).path("verificationToken").stringValue();
	}

	private HttpResponse<String> me(String access) throws Exception {
		return send("/users/me", "GET", null, access, null);
	}

	private HttpResponse<String> refresh(String token) throws Exception {
		return send("/auth/refresh", "POST", refreshBody(token), null, null);
	}

	private String refreshBody(String token) {
		return "{\"refreshToken\":\"" + token + "\"}";
	}

	private String access(HttpResponse<String> response) {
		return json.readTree(response.body()).path("accessToken").stringValue();
	}

	private HttpResponse<String> send(String path, String method, String body, String token, String origin)
			throws Exception {
		return send(path, method, body, token, origin, null, null);
	}

	private HttpResponse<String> send(String path, String method, String body, String token, String origin,
			String clientHeader, String cookie) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
		if (token != null) request.header("Authorization", "Bearer " + token);
		if (origin != null) request.header("Origin", origin);
		if (clientHeader != null) request.header(AuthCookieSupport.CLIENT_HEADER, clientHeader);
		if (cookie != null) request.header("Cookie", cookie);
		if (body != null) request.header("Content-Type", "application/json");
		request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
