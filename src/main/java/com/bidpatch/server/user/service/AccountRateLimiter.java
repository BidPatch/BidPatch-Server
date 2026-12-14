package com.bidpatch.server.user.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.util.function.Supplier;

@Component
public class AccountRateLimiter {
	private record Window(Instant ends, int count) {}

	private final Cache<String, Window> counters = Caffeine.newBuilder()
			.maximumSize(100_000)
			.expireAfterWrite(Duration.ofMinutes(10))
			.build();
	private final Clock clock = Clock.systemUTC();

	public void signup(String address) {
		increment("signup:" + address, 5, Duration.ofMinutes(10));
	}

	public <T> T login(String address, String email, Supplier<T> verify) {
		increment("login:" + address, 30, Duration.ofMinutes(5));
		String key = "email:" + email;
		Object lock = emailLocks[Math.floorMod(email.hashCode(), emailLocks.length)];
		synchronized (lock) {
			T result = verifyWithLimit(key, verify);
			counters.invalidate(key);
			return result;
		}
	}

	private final Object[] emailLocks = java.util.stream.IntStream.range(0, 128)
			.mapToObj(i -> new Object())
			.toArray();

	private <T> T verifyWithLimit(String key, Supplier<T> verify) {
		Window window = counters.getIfPresent(key);
		Instant now = clock.instant();
		if (window != null && now.isBefore(window.ends()) && window.count() >= 5) {
			throw limited(now, window.ends());
		}
		try {
			return verify.get();
		} catch (AccountException ex) {
			if ("INVALID_CREDENTIALS".equals(ex.code())) {
				increment(key, 5, Duration.ofMinutes(5));
			}
			throw ex;
		}
	}

	private void increment(String key, int limit, Duration duration) {
		counters.asMap().compute(key, (ignored, previous) -> {
			Instant now = clock.instant();
			if (previous == null || !now.isBefore(previous.ends())) {
				return new Window(now.plus(duration), 1);
			}
			if (previous.count() >= limit) {
				throw limited(now, previous.ends());
			}
			return new Window(previous.ends(), previous.count() + 1);
		});
	}

	private AccountException limited(Instant now, Instant end) {
		return new AccountException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED",
				"잠시 후 다시 시도해 주세요.", Duration.between(now, end).toSeconds() + 1);
	}
}
