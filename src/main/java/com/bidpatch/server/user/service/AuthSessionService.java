package com.bidpatch.server.user.service;

import com.bidpatch.server.user.domain.AuthRefreshToken;
import com.bidpatch.server.user.domain.AuthSession;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.repository.AuthRefreshTokenRepository;
import com.bidpatch.server.user.repository.AuthSessionRepository;
import com.bidpatch.server.user.repository.UserRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Optional;

@Service
public class AuthSessionService {
	public static final Duration ACCESS_TTL = Duration.ofMinutes(15);
	private static final Duration WEB_TTL = Duration.ofDays(7);

	public record Grant(UserSummary user, String sessionId, Instant sessionExpiresAt, String refreshToken) {}

	private final AuthSessionRepository authSessionRepository;
	private final AuthRefreshTokenRepository authRefreshTokenRepository;
	private final UserRepository userRepository;
	private final SecureRandom random = new SecureRandom();

	public AuthSessionService(AuthSessionRepository authSessionRepository,
			AuthRefreshTokenRepository authRefreshTokenRepository, UserRepository userRepository) {
		this.authSessionRepository = authSessionRepository;
		this.authRefreshTokenRepository = authRefreshTokenRepository;
		this.userRepository = userRepository;
	}

	@Transactional
	public Grant open(UserSummary account, boolean web) {
		Instant expiresAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).plus(web ? WEB_TTL : ACCESS_TTL);
		AuthSession session = authSessionRepository.save(
				new AuthSession(userRepository.getReferenceById(Long.valueOf(account.id())), expiresAt, web));
		return new Grant(account, session.getId(), expiresAt, web ? issueRefresh(session) : null);
	}

	@Transactional
	public Optional<Grant> rotate(String value) {
		AuthRefreshTokenRepository.TokenReference reference = reference(value).orElse(null);
		if (reference == null) {
			return Optional.empty();
		}
		AuthSession session = authSessionRepository.lockById(reference.getSessionId()).orElse(null);
		Instant now = Instant.now();
		if (session == null || !session.isActive(now)) {
			return Optional.empty();
		}
		if (reference.getGeneration() != session.getRefreshGeneration()) {
			session.revoke(now);
			return Optional.empty();
		}
		session.rotate();
		UserSummary account = UserSummary.from(session.getUser());
		return Optional.of(new Grant(account, session.getId(), session.getExpiresAt(), issueRefresh(session)));
	}

	@Transactional
	public void revokeByRefresh(String value) {
		reference(value).flatMap(token -> authSessionRepository.lockById(token.getSessionId()))
				.ifPresent(session -> session.revoke(Instant.now()));
	}

	@Transactional
	public void revoke(String sessionId) {
		authSessionRepository.lockById(sessionId).ifPresent(session -> session.revoke(Instant.now()));
	}

	@Transactional(readOnly = true)
	public boolean isActive(String sessionId, Long userId) {
		return authSessionRepository.existsByIdAndUser_IdAndRevokedAtIsNullAndExpiresAtAfter(sessionId, userId, Instant.now());
	}

	@Scheduled(fixedDelayString = "PT1H")
	@Transactional
	public void removeExpiredSessions() {
		authSessionRepository.deleteExpired(Instant.now());
	}

	private Optional<AuthRefreshTokenRepository.TokenReference> reference(String value) {
		if (value == null || value.length() != 43) {
			return Optional.empty();
		}
		return authRefreshTokenRepository.findReference(hash(value));
	}

	private String issueRefresh(AuthSession session) {
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		authRefreshTokenRepository.save(new AuthRefreshToken(hash(value), session));
		return value;
	}

	private byte[] hash(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}
}
