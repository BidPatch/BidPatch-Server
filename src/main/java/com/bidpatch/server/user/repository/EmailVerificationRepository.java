package com.bidpatch.server.user.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 회원가입 이메일 인증 상태를 Redis에 보관한다. 키에는 정규화 이메일의 SHA-256({@code emailHash})을 쓰고,
 * 코드와 인증 토큰은 해시로만 저장한다.
 */
@Repository
@RequiredArgsConstructor
public class EmailVerificationRepository {

	public enum VerifyOutcome { EXPIRED, VERIFIED, EXHAUSTED, MISMATCH }

	public record VerifyResult(VerifyOutcome outcome, int remainingAttempts) {}

	private static final String PREFIX = "bidpatch:email-verification:";
	private static final String TOKEN_PREFIX = "bidpatch:email-verified:";

	private static final RedisScript<Long> SAVE_CODE = RedisScript.of("""
			redis.call('DEL', KEYS[1])
			redis.call('HSET', KEYS[1], 'code_hash', ARGV[1], 'attempts', 0)
			redis.call('PEXPIRE', KEYS[1], ARGV[2])
			return 1
			""", Long.class);
	private static final RedisScript<Long> INCREMENT_WINDOW = RedisScript.of("""
			local count = redis.call('INCR', KEYS[1])
			if count == 1 then
				redis.call('PEXPIRE', KEYS[1], ARGV[1])
			end
			return count
			""", Long.class);
	private static final RedisScript<Long> DECREMENT_WINDOW = RedisScript.of("""
			if redis.call('EXISTS', KEYS[1]) == 1 and tonumber(redis.call('GET', KEYS[1])) > 0 then
				return redis.call('DECR', KEYS[1])
			end
			return 0
			""", Long.class);
	@SuppressWarnings("rawtypes")
	private static final RedisScript<List> VERIFY = RedisScript.of("""
			local stored = redis.call('HGET', KEYS[1], 'code_hash')
			if not stored then
				return {0, 0}
			end
			if stored == ARGV[1] then
				redis.call('DEL', KEYS[1])
				return {1, 0}
			end
			local maxAttempts = tonumber(ARGV[2])
			local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
			if attempts >= maxAttempts then
				redis.call('DEL', KEYS[1])
				return {2, 0}
			end
			return {3, maxAttempts - attempts}
			""", List.class);

	private final StringRedisTemplate redisTemplate;

	public boolean acquireCooldown(String emailHash, Duration ttl) {
		return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(cooldownKey(emailHash), "1", ttl));
	}

	public void releaseCooldown(String emailHash) {
		redisTemplate.delete(cooldownKey(emailHash));
	}

	public long cooldownRemainingSeconds(String emailHash) {
		return remainingSeconds(cooldownKey(emailHash));
	}

	public long incrementDailyCount(String emailHash, Duration window) {
		Long count = redisTemplate.execute(INCREMENT_WINDOW, List.of(dailyKey(emailHash)),
				Long.toString(window.toMillis()));
		return count == null ? 0 : count;
	}

	public void decrementDailyCount(String emailHash) {
		redisTemplate.execute(DECREMENT_WINDOW, List.of(dailyKey(emailHash)));
	}

	public long dailyRemainingSeconds(String emailHash) {
		return remainingSeconds(dailyKey(emailHash));
	}

	public void saveCode(String emailHash, String codeHash, Duration ttl) {
		redisTemplate.execute(SAVE_CODE, List.of(codeKey(emailHash)), codeHash, Long.toString(ttl.toMillis()));
	}

	public void deleteCode(String emailHash) {
		redisTemplate.delete(codeKey(emailHash));
	}

	public VerifyResult verify(String emailHash, String codeHash, int maxAttempts) {
		List<?> result = redisTemplate.execute(VERIFY, List.of(codeKey(emailHash)), codeHash,
				Integer.toString(maxAttempts));
		if (result == null || result.size() != 2) {
			throw new IllegalStateException("Unexpected verification script result");
		}
		int status = ((Number) result.get(0)).intValue();
		int remaining = ((Number) result.get(1)).intValue();
		VerifyOutcome outcome = switch (status) {
			case 0 -> VerifyOutcome.EXPIRED;
			case 1 -> VerifyOutcome.VERIFIED;
			case 2 -> VerifyOutcome.EXHAUSTED;
			case 3 -> VerifyOutcome.MISMATCH;
			default -> throw new IllegalStateException("Unexpected verification status " + status);
		};
		return new VerifyResult(outcome, remaining);
	}

	public void saveVerifiedToken(String tokenHash, String email, Duration ttl) {
		redisTemplate.opsForValue().set(tokenKey(tokenHash), email, ttl);
	}

	public Optional<String> findVerifiedEmail(String tokenHash) {
		return Optional.ofNullable(redisTemplate.opsForValue().get(tokenKey(tokenHash)));
	}

	public void deleteVerifiedToken(String tokenHash) {
		redisTemplate.delete(tokenKey(tokenHash));
	}

	private long remainingSeconds(String key) {
		Long seconds = redisTemplate.getExpire(key);
		return seconds == null || seconds < 1 ? 1 : seconds;
	}

	private static String codeKey(String emailHash) {
		return PREFIX + emailHash;
	}

	private static String cooldownKey(String emailHash) {
		return PREFIX + "cooldown:" + emailHash;
	}

	private static String dailyKey(String emailHash) {
		return PREFIX + "daily:" + emailHash;
	}

	private static String tokenKey(String tokenHash) {
		return TOKEN_PREFIX + tokenHash;
	}
}
