package com.bidpatch.server.user.controller;

import com.bidpatch.server.user.dto.LoginRequest;
import com.bidpatch.server.user.dto.MeResponse;
import com.bidpatch.server.user.dto.SessionResponse;
import com.bidpatch.server.user.dto.SignupRequest;
import com.bidpatch.server.user.dto.SignupResponse;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import com.bidpatch.server.user.service.AuthSessionService;
import com.bidpatch.server.user.service.UserException;
import com.bidpatch.server.user.service.UserService;
import com.bidpatch.server.user.service.UserService.IssuedSession;
import com.bidpatch.server.user.web.AuthHttpSupport;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
class UserController {

	private final UserService userService;
	private final AuthSessionService authSessionService;
	private final AuthHttpSupport authHttpSupport;

	@PostMapping("/auth/signup")
	@ResponseStatus(HttpStatus.CREATED)
	SignupResponse signup(@RequestBody SignupRequest request) {
		return userService.signup(request, authHttpSupport.clientAddress());
	}

	@PostMapping("/auth/login")
	ResponseEntity<SessionResponse> login(@RequestBody LoginRequest request) {
		IssuedSession session = userService.login(request, authHttpSupport.loginUsesCookie());
		return authHttpSupport.sessionResponse(session);
	}

	@PostMapping("/auth/refresh")
	ResponseEntity<SessionResponse> refresh() {
		return userService.refresh(authHttpSupport.webRefreshToken())
				.map(authHttpSupport::sessionResponse)
				.orElseThrow(RejectedRefresh::new);
	}

	@PostMapping("/auth/logout")
	ResponseEntity<Void> logout() {
		if (authHttpSupport.isWebClient()) {
			authSessionService.revokeByRefresh(authHttpSupport.webRefreshToken());
			return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, authHttpSupport.clearCookie()).build();
		}
		authSessionService.revoke(authHttpSupport.bearerSessionId());
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/users/me")
	ResponseEntity<MeResponse> me(@User UserSummary user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new MeResponse(user));
	}

	@ExceptionHandler(RejectedRefresh.class)
	ResponseEntity<ProblemDetail> rejectedRefresh() {
		ResponseEntity<ProblemDetail> response = UserExceptionHandler.response(UserException.authRequired());
		return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
				.header(HttpHeaders.SET_COOKIE, authHttpSupport.clearCookie()).body(response.getBody());
	}

	private static final class RejectedRefresh extends RuntimeException {}
}
