package com.bidpatch.server.user.service;

import com.bidpatch.server.mail.outbox.EmailOutboxRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.dto.LoginRequest;
import com.bidpatch.server.user.dto.LoginResponse;
import com.bidpatch.server.user.dto.NotificationPreferencesRequest;
import com.bidpatch.server.user.dto.RefreshTokenRequest;
import com.bidpatch.server.user.dto.RefreshTokenResponse;
import com.bidpatch.server.user.dto.SignupRequest;
import com.bidpatch.server.user.dto.SignupResponse;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.repository.UserRepository;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.security.AccountAuthenticationConfiguration.AccountPrincipal;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

@Service
public class UserService {

	private final UserRepository userRepository;
	private final EmailOutboxRepository emailOutboxRepository;
	private final PasswordEncoder passwordEncoder;
	private final EmailAddresses emailAddresses;
	private final SignupRateLimiter signupRateLimiter;
	private final AuthTokenService authTokenService;
	private final AuthenticationManager accountAuthenticationManager;
	private final EmailVerificationService emailVerificationService;
	private final boolean emailVerificationRequired;
	private final Clock clock = Clock.systemUTC();

	public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder, EmailAddresses emailAddresses,
			SignupRateLimiter signupRateLimiter, AuthTokenService authTokenService,
			AuthenticationManager accountAuthenticationManager, EmailVerificationService emailVerificationService,
			@Value("${bidpatch.auth.email-verification.required:true}") boolean emailVerificationRequired,
			Environment environment, EmailOutboxRepository emailOutboxRepository) {
		if (!emailVerificationRequired && environment.acceptsProfiles(Profiles.of("prod"))) {
			throw new IllegalStateException(
					"bidpatch.auth.email-verification.required must be true for the production environment");
		}
		this.userRepository = userRepository;
		this.emailOutboxRepository = emailOutboxRepository;
		this.passwordEncoder = passwordEncoder;
		this.emailAddresses = emailAddresses;
		this.signupRateLimiter = signupRateLimiter;
		this.authTokenService = authTokenService;
		this.accountAuthenticationManager = accountAuthenticationManager;
		this.emailVerificationService = emailVerificationService;
		this.emailVerificationRequired = emailVerificationRequired;
	}

	public SignupResponse signup(SignupRequest request, String address) {
		signupRateLimiter.check(address);
		String normalized = emailAddresses.normalize(request.email());
		String displayName = request.name() == null ? "" : request.name().strip();
		if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 120
				|| !validPasswordLength(request.password(), 8)) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST);
		}
		if (userRepository.existsByEmail(normalized)) {
			throw new ApplicationException(ErrorCode.EMAIL_ALREADY_EXISTS);
		}
		Instant emailVerifiedAt = null;
		if (emailVerificationRequired) {
			emailVerificationService.requireVerifiedEmail(request.verificationToken(), normalized);
			emailVerifiedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
		}
		try {
			User user = userRepository.saveAndFlush(new User(displayName, normalized,
					passwordEncoder.encode(request.password()), emailVerifiedAt));
			if (emailVerificationRequired) {
				emailVerificationService.consumeVerificationToken(request.verificationToken());
			}
			return new SignupResponse(UserSummary.from(user));
		} catch (DataIntegrityViolationException ex) {
			for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
				if (cause instanceof ConstraintViolationException violation && violation.getConstraintName() != null
						&& violation.getConstraintName().toLowerCase(Locale.ROOT).endsWith("uk_users_email")) {
					throw new ApplicationException(ErrorCode.EMAIL_ALREADY_EXISTS);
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
		String normalized = emailAddresses.normalize(email);
		if (!validPasswordLength(password, 1)) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST);
		}
		try {
			Authentication authentication = accountAuthenticationManager.authenticate(
					UsernamePasswordAuthenticationToken.unauthenticated(normalized, password));
			AccountPrincipal principal = (AccountPrincipal) authentication.getPrincipal();
			return principal.user();
		} catch (BadCredentialsException ex) {
			throw new ApplicationException(ErrorCode.INVALID_CREDENTIALS);
		} catch (AuthenticationServiceException ex) {
			throw new ApplicationException(ErrorCode.SERVICE_UNAVAILABLE, "인증 서비스를 사용할 수 없습니다.");
		}
	}

	@Transactional
	public UserSummary updateNotificationPreferences(Long userId, NotificationPreferencesRequest request) {
		if (request == null || request.emailNotificationsEnabled() == null) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST);
		}
		User user = userRepository.findById(userId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.AUTH_REQUIRED));
		user.updateEmailNotifications(request.emailNotificationsEnabled());
		if (!request.emailNotificationsEnabled()) {
			// 다시 켜도 대기 중이던 보완 메일을 보내지 않도록 설정 변경과 함께 종료한다.
			emailOutboxRepository.skipPendingAutoReviewEmails(userId, clock.instant());
		}
		return UserSummary.from(user);
	}

	public UserSummary getUserSummary(Long userId) {
		return userRepository.findById(userId).map(UserSummary::from)
				.orElseThrow(() -> new ApplicationException(ErrorCode.AUTH_REQUIRED));
	}

	private boolean validPasswordLength(String value, int minimum) {
		if (value == null || value.length() > 256) {
			return false;
		}
		int count = value.codePointCount(0, value.length());
		return count >= minimum && count <= 128;
	}
}
