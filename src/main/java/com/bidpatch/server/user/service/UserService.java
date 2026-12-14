package com.bidpatch.server.user.service;

import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.repository.UserRepository;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class UserService {
	private record EmailInput(@NotBlank @Email String value) {}

	private final UserRepository userRepository;
	private final PasswordEncoder passwordEncoder;
	private final Validator validator;
	private final AccountRateLimiter accountRateLimiter;
	private final String dummyHash;

	public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder, Validator validator,
			AccountRateLimiter accountRateLimiter) {
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.validator = validator;
		this.accountRateLimiter = accountRateLimiter;
		this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
	}

	public UserSummary signup(String name, String email, String password, String address) {
		accountRateLimiter.signup(address);
		String normalized = normalizeEmail(email);
		String displayName = name == null ? "" : name.strip();
		if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 120
				|| !validPasswordLength(password, 8)) {
			throw UserException.invalidRequest();
		}
		if (userRepository.existsByEmail(normalized)) {
			throw duplicateEmail();
		}
		try {
			return UserSummary.from(userRepository.saveAndFlush(new User(displayName, normalized, passwordEncoder.encode(password))));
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

	public UserSummary authenticate(String email, String password, String address) {
		String normalized = normalizeEmail(email);
		if (!validPasswordLength(password, 1)) {
			throw UserException.invalidRequest();
		}
		return accountRateLimiter.login(address, normalized, () -> {
			Optional<User> user = userRepository.findByEmail(normalized);
			boolean matches = passwordEncoder.matches(password, user.map(User::getPasswordHash).orElse(dummyHash));
			return user.filter(account -> matches).map(UserSummary::from)
					.orElseThrow(() -> new UserException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
							"이메일 또는 비밀번호를 확인해 주세요."));
		});
	}

	public UserSummary getMe(Long id) {
		return userRepository.findById(id).map(UserSummary::from).orElseThrow(UserException::authRequired);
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
