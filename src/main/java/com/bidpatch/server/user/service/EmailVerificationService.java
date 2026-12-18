package com.bidpatch.server.user.service;

import com.bidpatch.server.mail.EmailDeliveryException;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.EmailTemplates;
import com.bidpatch.server.user.dto.EmailVerificationResponse;
import com.bidpatch.server.user.dto.EmailVerificationTokenResponse;
import com.bidpatch.server.user.repository.EmailVerificationRepository;
import com.bidpatch.server.user.repository.EmailVerificationRepository.VerifyResult;
import com.bidpatch.server.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * 회원가입 6자리 이메일 인증. 코드 발송·확인과 가입 시 인증 토큰 검증을 맡는다.
 */
@Service
public class EmailVerificationService {

	public static final Duration CODE_TTL = Duration.ofMinutes(10);
	public static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);
	public static final Duration DAILY_WINDOW = Duration.ofHours(24);
	public static final int DAILY_LIMIT = 10;
	public static final int MAX_ATTEMPTS = 5;
	public static final Duration TOKEN_TTL = Duration.ofMinutes(30);

	private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);
	private static final Pattern CODE_PATTERN = Pattern.compile("\\d{6}");
	private static final int TOKEN_BYTES = 32;
	private static final int MAX_TOKEN_LENGTH = 128;

	private final EmailVerificationRepository verificationRepository;
	private final UserRepository userRepository;
	private final EmailSender emailSender;
	private final EmailAddresses emailAddresses;
	private final EmailVerificationRateLimiter rateLimiter;
	private final Clock clock;
	private final SecureRandom random = new SecureRandom();

	@Autowired
	public EmailVerificationService(EmailVerificationRepository verificationRepository, UserRepository userRepository,
			EmailSender emailSender, EmailAddresses emailAddresses, EmailVerificationRateLimiter rateLimiter) {
		this(verificationRepository, userRepository, emailSender, emailAddresses, rateLimiter, Clock.systemUTC());
	}

	EmailVerificationService(EmailVerificationRepository verificationRepository, UserRepository userRepository,
			EmailSender emailSender, EmailAddresses emailAddresses, EmailVerificationRateLimiter rateLimiter,
			Clock clock) {
		this.verificationRepository = verificationRepository;
		this.userRepository = userRepository;
		this.emailSender = emailSender;
		this.emailAddresses = emailAddresses;
		this.rateLimiter = rateLimiter;
		this.clock = clock;
	}

	public EmailVerificationResponse requestCode(String email, String address) {
		rateLimiter.check(address);
		String normalized = emailAddresses.normalize(email);
		if (userRepository.existsByEmail(normalized)) {
			throw UserException.duplicateEmail();
		}
		String emailHash = sha256(normalized);
		if (!verificationRepository.acquireCooldown(emailHash, RESEND_COOLDOWN)) {
			throw rateLimited(verificationRepository.cooldownRemainingSeconds(emailHash));
		}
		long sentToday = verificationRepository.incrementDailyCount(emailHash, DAILY_WINDOW);
		if (sentToday > DAILY_LIMIT) {
			verificationRepository.decrementDailyCount(emailHash);
			verificationRepository.releaseCooldown(emailHash);
			throw rateLimited(verificationRepository.dailyRemainingSeconds(emailHash));
		}
		String code = "%06d".formatted(random.nextInt(1_000_000));
		verificationRepository.saveCode(emailHash, codeHash(emailHash, code), CODE_TTL);
		Instant now = clock.instant();
		try {
			emailSender.send(EmailTemplates.verificationCode(normalized, code, CODE_TTL));
		} catch (EmailDeliveryException ex) {
			log.warn("Verification mail delivery failed", ex);
			verificationRepository.deleteCode(emailHash);
			verificationRepository.releaseCooldown(emailHash);
			verificationRepository.decrementDailyCount(emailHash);
			throw new UserException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_DELIVERY_FAILED",
					"인증 메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요.");
		}
		return new EmailVerificationResponse(normalized, now.plus(CODE_TTL), now.plus(RESEND_COOLDOWN));
	}

	public EmailVerificationTokenResponse verifyCode(String email, String code) {
		String normalized = emailAddresses.normalize(email);
		if (code == null || !CODE_PATTERN.matcher(code).matches()) {
			throw UserException.invalidRequest();
		}
		String emailHash = sha256(normalized);
		VerifyResult result = verificationRepository.verify(emailHash, codeHash(emailHash, code), MAX_ATTEMPTS);
		switch (result.outcome()) {
			case EXPIRED -> throw new UserException(HttpStatus.GONE, "EMAIL_VERIFICATION_EXPIRED",
					"인증코드가 만료되었습니다. 인증코드를 다시 받아 주세요.");
			case EXHAUSTED -> throw new UserException(HttpStatus.TOO_MANY_REQUESTS,
					"EMAIL_VERIFICATION_ATTEMPTS_EXCEEDED", "인증코드 입력 횟수를 초과했습니다. 인증코드를 다시 받아 주세요.");
			case MISMATCH -> throw UserException.verificationCodeMismatch(result.remainingAttempts());
			case VERIFIED -> {
			}
		}
		byte[] bytes = new byte[TOKEN_BYTES];
		random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		verificationRepository.saveVerifiedToken(sha256(token), normalized, TOKEN_TTL);
		return new EmailVerificationTokenResponse(normalized, token, clock.instant().plus(TOKEN_TTL));
	}

	/**
	 * 가입 요청의 인증 토큰이 유효하고 같은 이메일로 발급됐는지 확인한다. 토큰은 소비하지 않는다.
	 */
	public void requireVerifiedEmail(String verificationToken, String normalizedEmail) {
		if (verificationToken == null || verificationToken.isBlank() || verificationToken.length() > MAX_TOKEN_LENGTH) {
			throw verificationRequired();
		}
		String verifiedEmail = verificationRepository.findVerifiedEmail(sha256(verificationToken))
				.orElseThrow(EmailVerificationService::verificationRequired);
		if (!verifiedEmail.equals(normalizedEmail)) {
			throw verificationRequired();
		}
	}

	public void consumeVerificationToken(String verificationToken) {
		verificationRepository.deleteVerifiedToken(sha256(verificationToken));
	}

	private static UserException verificationRequired() {
		return new UserException(HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_REQUIRED",
				"이메일 인증을 완료해 주세요.");
	}

	private static UserException rateLimited(long retryAfterSeconds) {
		return new UserException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED", "잠시 후 다시 시도해 주세요.",
				retryAfterSeconds);
	}

	private static String codeHash(String emailHash, String code) {
		return sha256(emailHash + ":" + code);
	}

	static String sha256(String value) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
