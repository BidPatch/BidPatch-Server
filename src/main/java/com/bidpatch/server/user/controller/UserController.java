package com.bidpatch.server.user.controller;

import com.bidpatch.server.user.dto.LoginRequest;
import com.bidpatch.server.user.dto.LoginResponse;
import com.bidpatch.server.user.dto.MeResponse;
import com.bidpatch.server.user.dto.RefreshTokenRequest;
import com.bidpatch.server.user.dto.RefreshTokenResponse;
import com.bidpatch.server.user.dto.SignupRequest;
import com.bidpatch.server.user.dto.SignupResponse;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.security.User;
import com.bidpatch.server.user.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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

	@PostMapping("/auth/signup")
	@ResponseStatus(HttpStatus.CREATED)
	SignupResponse signup(@RequestBody SignupRequest request, HttpServletRequest servletRequest) {
		return userService.signup(request, servletRequest.getRemoteAddr());
	}

	@PostMapping("/auth/login")
	ResponseEntity<LoginResponse> login(@RequestBody LoginRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(userService.login(request));
	}

	@PostMapping("/auth/refresh")
	ResponseEntity<RefreshTokenResponse> refresh(@RequestBody RefreshTokenRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(userService.refresh(request));
	}

	@PostMapping("/auth/logout")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void logout(@AuthenticationPrincipal AuthenticatedUser user) {
		userService.logout(user);
	}

	@GetMapping("/users/me")
	ResponseEntity<MeResponse> me(@User UserSummary user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new MeResponse(user));
	}
}
