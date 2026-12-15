package com.bidpatch.server.user.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Component
public class SignupRateLimiter {
	private static final int LIMIT = 5;
	private static final Duration WINDOW_DURATION = Duration.ofMinutes(10);

	private record Window(Instant ends, int count) {}

	private final Cache<String, Window> counters = Caffeine.newBuilder()
			.maximumSize(100_000)
			.expireAfterWrite(WINDOW_DURATION)
			.build();
	private final Clock clock = Clock.systemUTC();

	public void check(String address) {
		counters.asMap().compute(address, (ignored, previous) -> {
			Instant now = clock.instant();
			if (previous == null || !now.isBefore(previous.ends())) {
				return new Window(now.plus(WINDOW_DURATION), 1);
			}
			if (previous.count() >= LIMIT) {
				throw limited(now, previous.ends());
			}
			return new Window(previous.ends(), previous.count() + 1);
		});
	}

	private UserException limited(Instant now, Instant end) {
		return new UserException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED",
				"잠시 후 다시 시도해 주세요.", Duration.between(now, end).toSeconds() + 1);
	}
}
