package com.bidpatch.server.user.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class RedisTokenRepository {

	private static final String VERSION = "version";
	private static final String REFRESH_HASH = "refresh_hash";
	private static final RedisScript<String> INITIALIZE_VERSION = RedisScript.of("""
			if redis.call('HSETNX', KEYS[1], 'version', ARGV[1]) == 1 then
				redis.call('EXPIRE', KEYS[1], ARGV[2])
			end
			return redis.call('HGET', KEYS[1], 'version')
			""", String.class);
	private static final RedisScript<Long> SAVE_REFRESH = RedisScript.of("""
			if redis.call('HGET', KEYS[1], 'version') ~= ARGV[1] then
				return 0
			end
			redis.call('HSET', KEYS[1], 'refresh_hash', ARGV[2])
			redis.call('EXPIRE', KEYS[1], ARGV[3])
			return 1
			""", Long.class);
	private static final RedisScript<Long> REVOKE = RedisScript.of("""
			if redis.call('HGET', KEYS[1], 'version') == ARGV[1] then
				return redis.call('DEL', KEYS[1])
			end
			return 0
			""", Long.class);

	private final StringRedisTemplate redisTemplate;

	public String getOrCreateVersion(Long userId) {
		return redisTemplate.execute(INITIALIZE_VERSION, List.of(key(userId)), UUID.randomUUID().toString(), "60");
	}

	public boolean saveRefreshToken(Long userId, String version, String refreshHash, Duration ttl) {
		return Long.valueOf(1).equals(redisTemplate.execute(SAVE_REFRESH, List.of(key(userId)), version,
				refreshHash, Long.toString(ttl.toSeconds())));
	}

	public boolean hasVersion(Long userId, String version) {
		HashOperations<String, String, String> tokens = redisTemplate.opsForHash();
		return version.equals(tokens.get(key(userId), VERSION));
	}

	public boolean hasRefreshToken(Long userId, String version, String refreshHash) {
		HashOperations<String, String, String> tokens = redisTemplate.opsForHash();
		List<String> state = tokens.multiGet(key(userId), List.of(VERSION, REFRESH_HASH));
		return version.equals(state.get(0)) && refreshHash.equals(state.get(1));
	}

	public void revoke(Long userId, String version) {
		redisTemplate.execute(REVOKE, List.of(key(userId)), version);
	}

	private String key(Long userId) {
		return "bidpatch:auth:" + userId;
	}
}
