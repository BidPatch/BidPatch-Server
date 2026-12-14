package com.bidpatch.server.user;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.*;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"BIDPATCH_WEB_ORIGIN=https://bidpatch.test"
})
class AccountApiTests {
	private static final String ORIGIN = "https://bidpatch.test";
	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	int port;

	@Autowired
	ObjectMapper json;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void registersAuthenticatesRotatesAndRevokesTheCorrectSession() throws Exception {
		String email = UUID.randomUUID() + "@example.test";
		String password = "Test-123";
		String login = """
				{"email":"%s","password":"%s"}
				""".formatted(email, password);
		try {
			HttpResponse<String> tooShort = send("/auth/signup", "POST", """
					{"name":"테스트","email":"%s","password":"Test-12"}
					""".formatted(email), null, null, null);
			assertThat(tooShort.statusCode()).isEqualTo(400);
			assertThat(json.readTree(tooShort.body()).path("code").stringValue()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> signup = send("/auth/signup", "POST", """
					{"name":"테스트","email":" %s ","password":"%s"}
					""".formatted(email.toUpperCase(java.util.Locale.ROOT), password), null, null, null);
			assertThat(signup.statusCode()).isEqualTo(201);
			JsonNode signedUpUser = json.readTree(signup.body()).path("user");
			String id = signedUpUser.path("id").stringValue();
			assertThat(id).isNotBlank();
			assertThat(signedUpUser.path("name").stringValue()).isEqualTo("테스트");
			assertThat(signedUpUser.path("email").stringValue()).isEqualTo(email);

			HttpResponse<String> duplicate = send("/auth/signup", "POST",
					"{\"name\":\"dup\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}",
					null, null, null);
			assertThat(duplicate.statusCode()).isEqualTo(409);
			for (int attempt = 0; attempt < 31; attempt++) {
				HttpResponse<String> deniedLogin = send("/auth/login", "POST",
						login.replace(password, "wrong password"), null, null, null);
				assertThat(deniedLogin.statusCode()).isEqualTo(401);
			}

			HttpResponse<String> signedIn = send("/auth/login", "POST", login, null, null, ORIGIN);
			assertThat(signedIn.statusCode()).isEqualTo(200);
			String oldCookie = cookie(signedIn);
			String oldAccess = access(signedIn);
			assertThat(json.readTree(signedIn.body()).path("user")).isEqualTo(signedUpUser);
			assertThat(json.readTree(me(oldAccess).body()).path("user")).isEqualTo(signedUpUser);
			assertThat(send("/users/me", "GET", null, null, oldCookie, null).statusCode()).isEqualTo(401);
			assertThat(me(oldAccess + "broken").statusCode()).isEqualTo(401);

			assertThat(send("/auth/refresh", "POST", null, null, oldCookie, "https://evil.test").statusCode())
					.isEqualTo(403);
			assertThat(send("/auth/refresh", "POST", null, null, oldCookie, null).statusCode()).isEqualTo(403);
			HttpResponse<String> refreshed = send("/auth/refresh", "POST", null, null, oldCookie, ORIGIN);
			assertThat(refreshed.statusCode()).isEqualTo(200);
			assertThat(cookie(refreshed)).isNotEqualTo(oldCookie);
			assertThat(me(access(refreshed)).statusCode()).isEqualTo(200);

			assertThat(send("/auth/refresh", "POST", null, null, oldCookie, ORIGIN).statusCode()).isEqualTo(401);
			assertThat(me(oldAccess).statusCode()).isEqualTo(401);
			assertThat(me(access(refreshed)).statusCode()).isEqualTo(401);

			HttpResponse<String> web = send("/auth/login", "POST", login, null, null, ORIGIN);
			HttpResponse<String> bearer = send("/auth/login", "POST", login, null, null, null);
			assertThat(bearer.headers().firstValue("Set-Cookie")).isEmpty();
			assertThat(send("/auth/logout", "POST", null, null, cookie(web), "https://evil.test").statusCode())
					.isEqualTo(403);
			assertThat(me(access(web)).statusCode()).isEqualTo(200);
			HttpResponse<String> webLogout = send("/auth/logout", "POST", null, null, cookie(web), ORIGIN);
			assertThat(webLogout.statusCode()).isEqualTo(204);
			assertThat(webLogout.headers().firstValue("Set-Cookie")).hasValueSatisfying(value ->
					assertThat(value).contains("Max-Age=0"));
			assertThat(me(access(web)).statusCode()).isEqualTo(401);
			assertThat(me(access(bearer)).statusCode()).isEqualTo(200);
			assertThat(send("/auth/logout", "POST", null, access(bearer), null, null).statusCode()).isEqualTo(204);
			assertThat(me(access(bearer)).statusCode()).isEqualTo(401);

			// Signup still counts attempts from this client independently of login.
			String signupRetry = "{\"name\":\"dup\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
			assertThat(send("/auth/signup", "POST", signupRetry, null, null, null).statusCode()).isEqualTo(409);
			assertThat(send("/auth/signup", "POST", signupRetry, null, null, null).statusCode()).isEqualTo(409);
			HttpResponse<String> limitedSignup = send("/auth/signup", "POST", signupRetry, null, null, null);
			assertThat(limitedSignup.statusCode()).isEqualTo(429);
			assertThat(limitedSignup.headers().firstValue("Retry-After")).isPresent();
		} finally {
			jdbc.update("delete from auth_sessions where user_id in (select id from users where email = ?)", email);
			jdbc.update("delete from users where email = ?", email);
		}
	}

	private HttpResponse<String> me(String access) throws Exception {
		return send("/users/me", "GET", null, access, null, null);
	}

	private String cookie(HttpResponse<String> response) {
		String value = response.headers().firstValue("Set-Cookie").orElseThrow();
		assertThat(value).contains("HttpOnly", "Secure", "SameSite=Lax");
		return value.split(";", 2)[0];
	}

	private String access(HttpResponse<String> response) {
		return json.readTree(response.body()).path("accessToken").stringValue();
	}

	private HttpResponse<String> send(String path, String method, String body, String token, String cookie, String origin)
			throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
		if (token != null) request.header("Authorization", "Bearer " + token);
		if (cookie != null) request.header("Cookie", cookie);
		if (origin != null) request.header("Origin", origin).header("X-BidPatch-Client", "web");
		if (body != null) request.header("Content-Type", "application/json");
		request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
