package com.bidpatch.server.user.controller;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.user.dto.EmailVerificationConfirmRequest;
import com.bidpatch.server.user.dto.EmailVerificationRequest;
import com.bidpatch.server.user.dto.EmailVerificationResponse;
import com.bidpatch.server.user.dto.EmailVerificationTokenResponse;
import com.bidpatch.server.user.dto.LoginRequest;
import com.bidpatch.server.user.dto.LoginResponse;
import com.bidpatch.server.user.dto.MeResponse;
import com.bidpatch.server.user.dto.RefreshTokenRequest;
import com.bidpatch.server.user.dto.RefreshTokenResponse;
import com.bidpatch.server.user.dto.SignupRequest;
import com.bidpatch.server.user.dto.SignupResponse;
import com.bidpatch.server.user.dto.NotificationPreferencesRequest;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.security.User;
import com.bidpatch.server.user.service.EmailVerificationService;
import com.bidpatch.server.user.service.UserService;
import com.bidpatch.server.user.web.AuthCookieSupport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
class UserController {

	private final UserService userService;
	private final EmailVerificationService emailVerificationService;
	private final AuthCookieSupport authCookieSupport;

	@PostMapping("/auth/email-verifications")
	ResponseEntity<EmailVerificationResponse> requestEmailVerification(@RequestBody EmailVerificationRequest request,
			HttpServletRequest servletRequest) {
		EmailVerificationResponse response = emailVerificationService.requestCode(request.email(),
				servletRequest.getRemoteAddr());
		return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore()).body(response);
	}

	@PostMapping("/auth/email-verifications/verify")
	ResponseEntity<EmailVerificationTokenResponse> verifyEmail(@RequestBody EmailVerificationConfirmRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(emailVerificationService.verifyCode(request.email(), request.code()));
	}

	@PostMapping("/auth/signup")
	@ResponseStatus(HttpStatus.CREATED)
	SignupResponse signup(@RequestBody SignupRequest request, HttpServletRequest servletRequest) {
		return userService.signup(request, servletRequest.getRemoteAddr());
	}

	@PostMapping("/auth/login")
	ResponseEntity<LoginResponse> login(@RequestBody LoginRequest request, HttpServletRequest servletRequest) {
		boolean webClient = authCookieSupport.isWebClient(servletRequest);
		if (webClient) {
			authCookieSupport.requireAllowedWebOrigin(servletRequest);
		}
		LoginResponse tokens = userService.login(request);
		ResponseEntity.BodyBuilder response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
		if (webClient) {
			response.header(HttpHeaders.SET_COOKIE, authCookieSupport.issueRefreshCookie(tokens.refreshToken()));
			return response.body(tokens.withoutRefreshToken());
		}
		return response.body(tokens);
	}

	@PostMapping("/auth/refresh")
	ResponseEntity<RefreshTokenResponse> refresh(@RequestBody(required = false) RefreshTokenRequest request,
			HttpServletRequest servletRequest, HttpServletResponse servletResponse) {
		boolean webClient = authCookieSupport.isWebClient(servletRequest);
		if (webClient) {
			authCookieSupport.requireAllowedWebOrigin(servletRequest);
			Optional<String> cookieToken = authCookieSupport.extractRefreshCookie(servletRequest);
			if (cookieToken.isEmpty()) {
				throw new ApplicationException(ErrorCode.AUTH_REQUIRED);
			}
			String refreshToken = cookieToken.get();
			if (refreshToken.isBlank()) {
				servletResponse.addHeader(HttpHeaders.SET_COOKIE, authCookieSupport.clearRefreshCookie());
				throw new ApplicationException(ErrorCode.AUTH_REQUIRED);
			}
			try {
				return ResponseEntity.ok().cacheControl(CacheControl.noStore())
						.body(userService.refresh(new RefreshTokenRequest(refreshToken)));
			} catch (ApplicationException ex) {
				if (ex.getStatus() == HttpStatus.UNAUTHORIZED) {
					servletResponse.addHeader(HttpHeaders.SET_COOKIE, authCookieSupport.clearRefreshCookie());
				}
				throw ex;
			}
		}
		if (request == null) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST);
		}
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(userService.refresh(request));
	}

	@PostMapping("/auth/logout")
	ResponseEntity<Void> logout(@User AuthenticatedUser user, HttpServletRequest servletRequest) {
		boolean webClient = authCookieSupport.isWebClient(servletRequest);
		if (webClient) {
			authCookieSupport.requireAllowedWebOrigin(servletRequest);
		}
		userService.logout(user);
		ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.NO_CONTENT)
				.cacheControl(CacheControl.noStore());
		if (webClient) {
			response.header(HttpHeaders.SET_COOKIE, authCookieSupport.clearRefreshCookie());
		}
		return response.build();
	}

	@GetMapping("/users/me")
	ResponseEntity<MeResponse> me(@User UserSummary user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new MeResponse(user));
	}

	@PatchMapping("/users/me/notification-preferences")
	ResponseEntity<MeResponse> updateNotificationPreferences(
			@User UserSummary user,
			@RequestBody(required = false) NotificationPreferencesRequest request
	) {
		UserSummary updated = userService.updateNotificationPreferences(user.userId(), request);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new MeResponse(updated));
	}
}
