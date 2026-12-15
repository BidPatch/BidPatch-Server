package com.bidpatch.server.user;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.*;
import java.time.Instant;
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

			HttpResponse<String> signup = send("/auth/signup", "POST", """
					{"name":"테스트","email":" %s ","password":"%s"}
					""".formatted(email.toUpperCase(java.util.Locale.ROOT), password), null, null);
			assertThat(signup.statusCode()).isEqualTo(201);
			JsonNode signedUpUser = json.readTree(signup.body()).path("user");
			String id = signedUpUser.path("id").stringValue();
			assertThat(id).isNotBlank();
			redisKey = "bidpatch:auth:" + id;
			assertThat(signedUpUser.path("name").stringValue()).isEqualTo("테스트");
			assertThat(signedUpUser.path("email").stringValue()).isEqualTo(email);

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
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
		if (token != null) request.header("Authorization", "Bearer " + token);
		if (origin != null) request.header("Origin", origin);
		if (body != null) request.header("Content-Type", "application/json");
		request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
