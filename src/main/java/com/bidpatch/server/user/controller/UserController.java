package com.bidpatch.server.user.controller;

import com.bidpatch.server.user.dto.LoginRequest;
import com.bidpatch.server.user.dto.MeResponse;
import com.bidpatch.server.user.dto.SessionResponse;
import com.bidpatch.server.user.dto.SignupRequest;
import com.bidpatch.server.user.dto.SignupResponse;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.AccessTokens;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.security.User;
import com.bidpatch.server.user.service.AuthSessionService;
import com.bidpatch.server.user.service.UserException;
import com.bidpatch.server.user.service.UserService;
import com.bidpatch.server.user.web.ClientIp;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@RestController
@RequestMapping("/api/v1")
class UserController {
	private static final String COOKIE = "__Secure-bidpatch-refresh";
	private static final String WEB_HEADER = "X-BidPatch-Client";
	private static final String AUTH_PATH = "/api/v1/auth";

	private final UserService userService;
	private final AuthSessionService authSessionService;
	private final AccessTokens accessTokens;
	private final String webOrigin;

	UserController(UserService userService, AuthSessionService authSessionService, AccessTokens accessTokens,
			@Value("${BIDPATCH_WEB_ORIGIN:}") String webOrigin) {
		this.userService = userService;
		this.authSessionService = authSessionService;
		this.accessTokens = accessTokens;
		this.webOrigin = webOrigin;
	}

	@PostMapping("/auth/signup")
	@ResponseStatus(HttpStatus.CREATED)
	SignupResponse signup(@RequestBody SignupRequest signupRequest, @ClientIp String clientIp) {
		UserSummary user = userService.signup(signupRequest.name(), signupRequest.email(), signupRequest.password(),
				clientIp);
		return new SignupResponse(user);
	}

	@PostMapping("/auth/login")
	ResponseEntity<SessionResponse> login(@RequestBody LoginRequest loginRequest, @ClientIp String clientIp,
			@RequestHeader(name = WEB_HEADER, required = false) String client,
			@RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin) {
		boolean web = "web".equals(client);
		if (web) {
			requireWebOrigin(client, origin);
		}
		accessTokens.requireConfigured();
		UserSummary user = userService.authenticate(loginRequest.email(), loginRequest.password(), clientIp);
		return response(authSessionService.open(user, web));
	}

	@PostMapping("/auth/refresh")
	ResponseEntity<SessionResponse> refresh(@CookieValue(name = COOKIE, required = false) String cookie,
			@RequestHeader(name = WEB_HEADER, required = false) String client,
			@RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin) {
		requireWebOrigin(client, origin);
		accessTokens.requireConfigured();
		Optional<AuthSessionService.Grant> grant = authSessionService.rotate(cookie);
		if (grant.isEmpty()) {
			throw new RejectedRefresh();
		}
		return response(grant.get());
	}

	@PostMapping("/auth/logout")
	ResponseEntity<Void> logout(@CookieValue(name = COOKIE, required = false) String cookie,
			@RequestHeader(name = WEB_HEADER, required = false) String client,
			@RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin,
			JwtAuthenticationToken authentication) {
		if ("web".equals(client)) {
			requireWebOrigin(client, origin);
			authSessionService.revokeByRefresh(cookie);
			return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, clearCookie()).build();
		}
		if (authentication == null) {
			throw UserException.authRequired();
		}
		authSessionService.revoke(authentication.getToken().getClaimAsString("sid"));
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/users/me")
	ResponseEntity<MeResponse> me(@User AuthenticatedUser user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new MeResponse(userService.getMe(user.userId())));
	}

	@ExceptionHandler(RejectedRefresh.class)
	ResponseEntity<ProblemDetail> rejectedRefresh() {
		UserException error = UserException.authRequired();
		ResponseEntity<ProblemDetail> response = UserExceptionHandler.response(error);
		return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
				.header(HttpHeaders.SET_COOKIE, clearCookie()).body(response.getBody());
	}

	private ResponseEntity<SessionResponse> response(AuthSessionService.Grant grant) {
		SessionResponse session = accessTokens.issue(grant);
		ResponseEntity.BodyBuilder builder = ResponseEntity.ok().cacheControl(CacheControl.noStore());
		if (grant.refreshToken() != null) {
			long seconds = Math.max(1, Duration.between(Instant.now(), grant.sessionExpiresAt()).toSeconds());
			builder.header(HttpHeaders.SET_COOKIE, cookie(grant.refreshToken(), seconds));
		}
		return builder.body(session);
	}

	private void requireWebOrigin(String client, String origin) {
		if (webOrigin.isBlank() || !"web".equals(client) || !webOrigin.equals(origin)) {
			throw new UserException(HttpStatus.FORBIDDEN, "AUTH_ORIGIN_NOT_ALLOWED", "허용된 웹 요청이 아닙니다.");
		}
	}

	private String clearCookie() {
		return cookie("", 0);
	}

	private String cookie(String value, long maxAge) {
		return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(true).sameSite("Lax")
				.path(AUTH_PATH).maxAge(maxAge).build().toString();
	}

	private static final class RejectedRefresh extends RuntimeException {}
}
