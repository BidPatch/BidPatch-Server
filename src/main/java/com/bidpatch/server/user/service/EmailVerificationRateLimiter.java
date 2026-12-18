package com.bidpatch.server.user.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 인증코드 발송 요청을 IP당 1시간 20회로 제한한다. {@link SignupRateLimiter}와 같은 단일 인스턴스 메모리 방식이다.
 */
@Component
public class EmailVerificationRateLimiter {
	static final int LIMIT = 20;
	static final Duration WINDOW_DURATION = Duration.ofHours(1);

	private record Window(Instant ends, int count) {}

	private final Cache<String, Window> counters = Caffeine.newBuilder()
			.maximumSize(100_000)
			.expireAfterWrite(WINDOW_DURATION)
			.build();
	private final Clock clock;

	public EmailVerificationRateLimiter() {
		this(Clock.systemUTC());
	}

	EmailVerificationRateLimiter(Clock clock) {
		this.clock = clock;
	}

	public void check(String address) {
		counters.asMap().compute(address, (ignored, previous) -> {
			Instant now = clock.instant();
			if (previous == null || !now.isBefore(previous.ends())) {
				return new Window(now.plus(WINDOW_DURATION), 1);
			}
			if (previous.count() >= LIMIT) {
				throw new UserException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED",
						"잠시 후 다시 시도해 주세요.", Duration.between(now, previous.ends()).toSeconds() + 1);
			}
			return new Window(previous.ends(), previous.count() + 1);
		});
	}
}
