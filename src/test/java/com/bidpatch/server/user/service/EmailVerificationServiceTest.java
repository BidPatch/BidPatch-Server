package com.bidpatch.server.user.service;

import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.exception.EmailDeliveryException;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.user.dto.EmailVerificationResponse;
import com.bidpatch.server.user.dto.EmailVerificationTokenResponse;
import com.bidpatch.server.user.repository.EmailVerificationRepository;
import com.bidpatch.server.user.repository.UserRepository;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers
class EmailVerificationServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-18T07:00:00Z");
	private static final String EMAIL = "user@example.com";
	private static final String ADDRESS = "203.0.113.10";

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	private static LettuceConnectionFactory connectionFactory;
	private static StringRedisTemplate redisTemplate;
	private static ValidatorFactory validatorFactory;

	private final UserRepository userRepository = mock(UserRepository.class);
	private final RecordingSender sender = new RecordingSender();
	private EmailVerificationService service;

	@BeforeAll
	static void connect() {
		connectionFactory = new LettuceConnectionFactory(
				new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)));
		connectionFactory.afterPropertiesSet();
		connectionFactory.start();
		redisTemplate = new StringRedisTemplate(connectionFactory);
		validatorFactory = Validation.buildDefaultValidatorFactory();
	}

	@AfterAll
	static void disconnect() {
		connectionFactory.destroy();
		validatorFactory.close();
	}

	@BeforeEach
	void setUp() {
		Set<String> keys = redisTemplate.keys("bidpatch:*");
		if (keys != null && !keys.isEmpty()) {
			redisTemplate.delete(keys);
		}
		service = new EmailVerificationService(new EmailVerificationRepository(redisTemplate), userRepository, sender,
				new EmailAddresses(validatorFactory.getValidator()), new EmailVerificationRateLimiter(),
				Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@Test
	void sendsCodeAndExchangesItForSingleEmailToken() {
		EmailVerificationResponse sent = service.requestCode("  User@Example.COM ", ADDRESS);

		assertThat(sent.email()).isEqualTo(EMAIL);
		assertThat(sent.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(10)));
		assertThat(sent.resendAvailableAt()).isEqualTo(NOW.plusSeconds(60));
		assertThat(sender.messages).singleElement().satisfies(message -> assertThat(message.to()).isEqualTo(EMAIL));
		assertThat(redisTemplate.keys("bidpatch:*")).noneMatch(key -> key.contains("@"));
		assertThat(redisTemplate.getExpire("bidpatch:email-verification:" + EmailVerificationService.sha256(EMAIL)))
				.isBetween(590L, 600L);

		EmailVerificationTokenResponse verified = service.verifyCode(EMAIL, lastCode());

		assertThat(verified.email()).isEqualTo(EMAIL);
		assertThat(verified.verificationToken()).hasSize(43);
		assertThat(verified.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
		service.requireVerifiedEmail(verified.verificationToken(), EMAIL);
		assertThatThrownBy(() -> service.requireVerifiedEmail(verified.verificationToken(), "other@example.com"))
				.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_REQUIRED"));
		assertThatThrownBy(() -> service.verifyCode(EMAIL, lastCode()))
				.satisfies(error -> assertCode(error, HttpStatus.GONE, "EMAIL_VERIFICATION_EXPIRED"));

		service.consumeVerificationToken(verified.verificationToken());

		assertThatThrownBy(() -> service.requireVerifiedEmail(verified.verificationToken(), EMAIL))
				.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_REQUIRED"));
	}

	@Test
	void rejectsRegisteredEmailBeforeSending() {
		when(userRepository.existsByEmail(EMAIL)).thenReturn(true);

		assertThatThrownBy(() -> service.requestCode(EMAIL, ADDRESS))
				.satisfies(error -> assertCode(error, HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS"));
		assertThat(sender.messages).isEmpty();
	}

	@Test
	void enforcesResendCooldownAndInvalidatesPreviousCodeOnResend() {
		service.requestCode(EMAIL, ADDRESS);
		String firstCode = lastCode();

		assertThatThrownBy(() -> service.requestCode(EMAIL, ADDRESS)).satisfies(error -> {
			assertCode(error, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED");
			assertThat(((ApplicationException) error).getRetryAfter()).isBetween(1L, 60L);
		});

		expireCooldown();
		service.requestCode(EMAIL, ADDRESS);
		String secondCode = lastCode();

		if (!firstCode.equals(secondCode)) {
			assertThatThrownBy(() -> service.verifyCode(EMAIL, firstCode))
					.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_CODE_MISMATCH"));
		}
		assertThat(service.verifyCode(EMAIL, secondCode).verificationToken()).isNotBlank();
	}

	@Test
	void deletesCodeAfterFifthWrongAttempt() {
		service.requestCode(EMAIL, ADDRESS);
		String code = lastCode();
		String wrong = code.equals("000000") ? "000001" : "000000";

		for (int remaining = 4; remaining >= 1; remaining--) {
			int expected = remaining;
			assertThatThrownBy(() -> service.verifyCode(EMAIL, wrong)).satisfies(error -> {
				assertCode(error, HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_CODE_MISMATCH");
				assertThat(((ApplicationException) error).getRemainingAttempts()).isEqualTo(expected);
			});
		}
		assertThatThrownBy(() -> service.verifyCode(EMAIL, wrong))
				.satisfies(error -> assertCode(error, HttpStatus.TOO_MANY_REQUESTS, "EMAIL_VERIFICATION_ATTEMPTS_EXCEEDED"));
		assertThatThrownBy(() -> service.verifyCode(EMAIL, code))
				.satisfies(error -> assertCode(error, HttpStatus.GONE, "EMAIL_VERIFICATION_EXPIRED"));
	}

	@Test
	void rejectsMalformedCodeAndUnknownEmail() {
		assertThatThrownBy(() -> service.verifyCode(EMAIL, "12345"))
				.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "INVALID_REQUEST"));
		assertThatThrownBy(() -> service.verifyCode(EMAIL, "12345a"))
				.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "INVALID_REQUEST"));
		assertThatThrownBy(() -> service.verifyCode("not-an-email", "123456"))
				.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "INVALID_REQUEST"));
		assertThatThrownBy(() -> service.verifyCode(EMAIL, "123456"))
				.satisfies(error -> assertCode(error, HttpStatus.GONE, "EMAIL_VERIFICATION_EXPIRED"));
		assertThatThrownBy(() -> service.requireVerifiedEmail(null, EMAIL))
				.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_REQUIRED"));
		assertThatThrownBy(() -> service.requireVerifiedEmail("unknown-token", EMAIL))
				.satisfies(error -> assertCode(error, HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_REQUIRED"));
	}

	@Test
	void rollsBackCodeCooldownAndDailyCountWhenDeliveryFails() {
		sender.fail = true;

		assertThatThrownBy(() -> service.requestCode(EMAIL, ADDRESS))
				.satisfies(error -> assertCode(error, HttpStatus.SERVICE_UNAVAILABLE, "MAIL_DELIVERY_FAILED"));
		String emailHash = EmailVerificationService.sha256(EMAIL);
		assertThat(redisTemplate.hasKey("bidpatch:email-verification:" + emailHash)).isFalse();
		assertThat(redisTemplate.opsForValue().get("bidpatch:email-verification:daily:" + emailHash)).isEqualTo("0");

		sender.fail = false;
		service.requestCode(EMAIL, ADDRESS);

		assertThat(redisTemplate.opsForValue().get("bidpatch:email-verification:daily:" + emailHash)).isEqualTo("1");
	}

	@Test
	void limitsDailySendsPerEmail() {
		for (int sent = 0; sent < EmailVerificationService.DAILY_LIMIT; sent++) {
			service.requestCode(EMAIL, ADDRESS);
			expireCooldown();
		}

		assertThatThrownBy(() -> service.requestCode(EMAIL, ADDRESS)).satisfies(error -> {
			assertCode(error, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED");
			assertThat(((ApplicationException) error).getRetryAfter()).isGreaterThan(3600L);
		});
		assertThat(sender.messages).hasSize(EmailVerificationService.DAILY_LIMIT);
		assertThat(redisTemplate.hasKey("bidpatch:email-verification:cooldown:" + EmailVerificationService.sha256(EMAIL)))
				.isFalse();
	}

	@Test
	void limitsRequestsPerAddress() {
		EmailVerificationRateLimiter limiter = new EmailVerificationRateLimiter(Clock.fixed(NOW, ZoneOffset.UTC));
		for (int request = 0; request < EmailVerificationRateLimiter.LIMIT; request++) {
			limiter.check(ADDRESS);
		}

		assertThatThrownBy(() -> limiter.check(ADDRESS)).satisfies(error -> {
			assertCode(error, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED");
			assertThat(((ApplicationException) error).getRetryAfter()).isEqualTo(3601L);
		});
		limiter.check("198.51.100.7");
	}

	private void expireCooldown() {
		redisTemplate.delete("bidpatch:email-verification:cooldown:" + EmailVerificationService.sha256(EMAIL));
	}

	private String lastCode() {
		String subject = sender.messages.getLast().subject();
		return subject.substring(subject.length() - 6);
	}

	private static void assertCode(Throwable error, HttpStatus status, String code) {
		assertThat(error).isInstanceOf(ApplicationException.class);
		ApplicationException exception = (ApplicationException) error;
		assertThat(exception.getStatus()).isEqualTo(status);
		assertThat(exception.getCode()).isEqualTo(code);
	}

	private static final class RecordingSender implements EmailSender {
		private final List<EmailMessage> messages = new ArrayList<>();
		private boolean fail;

		@Override
		public void send(EmailMessage message) {
			if (fail) {
				throw new EmailDeliveryException("SMTP unavailable", new RuntimeException("connection refused"));
			}
			messages.add(message);
		}
	}
}
