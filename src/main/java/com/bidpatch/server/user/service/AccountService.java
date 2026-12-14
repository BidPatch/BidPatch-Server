package com.bidpatch.server.user.service;

import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.dto.UserResponse;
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
import java.util.UUID;

@Service
public class AccountService {
	private record EmailInput(@NotBlank @Email String value) {}

	private final UserRepository users;
	private final PasswordEncoder passwords;
	private final Validator validator;
	private final AccountRateLimiter rateLimiter;
	private final String dummyHash;

	public AccountService(UserRepository users, PasswordEncoder passwords, Validator validator, AccountRateLimiter rateLimiter) {
		this.users = users;
		this.passwords = passwords;
		this.validator = validator;
		this.rateLimiter = rateLimiter;
		this.dummyHash = passwords.encode(UUID.randomUUID().toString());
	}

	public UserResponse signup(String name, String email, String password, String address) {
		rateLimiter.signup(address);
		String normalized = normalizeEmail(email);
		String displayName = name == null ? "" : name.strip();
		if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 120
				|| !validPasswordLength(password, 15)) {
			throw AccountException.invalidRequest();
		}
		if (users.existsByEmail(normalized)) {
			throw duplicateEmail();
		}
		try {
			return UserResponse.from(users.saveAndFlush(new User(displayName, normalized, passwords.encode(password))));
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

	public UserResponse authenticate(String email, String password, String address) {
		String normalized = normalizeEmail(email);
		if (!validPasswordLength(password, 1)) {
			throw AccountException.invalidRequest();
		}
		return rateLimiter.login(address, normalized, () -> {
			var user = users.findByEmail(normalized);
			boolean matches = passwords.matches(password, user.map(User::getPasswordHash).orElse(dummyHash));
			return user.filter(account -> matches).map(UserResponse::from)
					.orElseThrow(() -> new AccountException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
							"이메일 또는 비밀번호를 확인해 주세요."));
		});
	}

	public UserResponse getMe(Long id) {
		return users.findById(id).map(UserResponse::from).orElseThrow(AccountException::authRequired);
	}

	private String normalizeEmail(String input) {
		String normalized = input == null ? "" : input.strip().toLowerCase(Locale.ROOT);
		if (normalized.length() > 254 || !validator.validate(new EmailInput(normalized)).isEmpty()) {
			throw AccountException.invalidRequest();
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

	private AccountException duplicateEmail() {
		return new AccountException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "이미 가입된 이메일입니다.");
	}
}
