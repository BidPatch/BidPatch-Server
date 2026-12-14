package com.bidpatch.server.user.service;

import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.dto.LoginRequest;
import com.bidpatch.server.user.dto.LoginResponse;
import com.bidpatch.server.user.dto.RefreshTokenRequest;
import com.bidpatch.server.user.dto.RefreshTokenResponse;
import com.bidpatch.server.user.dto.SignupRequest;
import com.bidpatch.server.user.dto.SignupResponse;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.repository.UserRepository;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.security.AccountAuthenticationConfiguration.AccountPrincipal;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;

@Service
public class UserService {

	private record EmailInput(@NotBlank @Email String value) {}

	private final UserRepository userRepository;
	private final PasswordEncoder passwordEncoder;
	private final Validator validator;
	private final SignupRateLimiter signupRateLimiter;
	private final AuthTokenService authTokenService;
	private final AuthenticationManager accountAuthenticationManager;

	public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder, Validator validator,
			SignupRateLimiter signupRateLimiter, AuthTokenService authTokenService,
			AuthenticationManager accountAuthenticationManager) {
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.validator = validator;
		this.signupRateLimiter = signupRateLimiter;
		this.authTokenService = authTokenService;
		this.accountAuthenticationManager = accountAuthenticationManager;
	}

	public SignupResponse signup(SignupRequest request, String address) {
		signupRateLimiter.check(address);
		String normalized = normalizeEmail(request.email());
		String displayName = request.name() == null ? "" : request.name().strip();
		if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 120
				|| !validPasswordLength(request.password(), 8)) {
			throw UserException.invalidRequest();
		}
		if (userRepository.existsByEmail(normalized)) {
			throw duplicateEmail();
		}
		try {
			User user = userRepository.saveAndFlush(new User(displayName, normalized, passwordEncoder.encode(request.password())));
			return new SignupResponse(UserSummary.from(user));
		} catch (DataIntegrityViolationException ex) {
			for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
				if (cause instanceof ConstraintViolationException violation && violation.getConstraintName() != null
						&& violation.getConstraintName().toLowerCase(Locale.ROOT).endsWith("uk_users_email")) {
					throw duplicateEmail();
				}
			}
			throw ex;
		}
	}

	public LoginResponse login(LoginRequest request) {
		UserSummary user = authenticate(request.email(), request.password());
		return authTokenService.issueTokens(Long.valueOf(user.id()));
	}

	public RefreshTokenResponse refresh(RefreshTokenRequest request) {
		return authTokenService.refreshAccessToken(request.refreshToken());
	}

	public void logout(AuthenticatedUser user) {
		authTokenService.revokeTokens(user.userId(), user.sessionVersion());
	}

	private UserSummary authenticate(String email, String password) {
		String normalized = normalizeEmail(email);
		if (!validPasswordLength(password, 1)) {
			throw UserException.invalidRequest();
		}
		try {
			Authentication authentication = accountAuthenticationManager.authenticate(
					UsernamePasswordAuthenticationToken.unauthenticated(normalized, password));
			AccountPrincipal principal = (AccountPrincipal) authentication.getPrincipal();
			return principal.user();
		} catch (BadCredentialsException ex) {
			throw new UserException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호를 확인해 주세요.");
		} catch (AuthenticationServiceException ex) {
			throw new UserException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "인증 서비스를 사용할 수 없습니다.");
		}
	}

	public UserSummary getUserSummary(Long userId) {
		return userRepository.findById(userId).map(UserSummary::from).orElseThrow(UserException::authRequired);
	}

	private String normalizeEmail(String input) {
		String normalized = input == null ? "" : input.strip().toLowerCase(Locale.ROOT);
		if (normalized.length() > 254 || !validator.validate(new EmailInput(normalized)).isEmpty()) {
			throw UserException.invalidRequest();
		}
		return normalized;
	}

	private boolean validPasswordLength(String value, int minimum) {
		if (value == null || value.length() > 256) {
			return false;
		}
		int count = value.codePointCount(0, value.length());
		return count >= minimum && count <= 128;
	}

	private UserException duplicateEmail() {
		return new UserException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "이미 가입된 이메일입니다.");
	}
}
