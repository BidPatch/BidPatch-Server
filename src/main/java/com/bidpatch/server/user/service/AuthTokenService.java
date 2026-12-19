package com.bidpatch.server.user.service;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.user.dto.LoginResponse;
import com.bidpatch.server.user.dto.RefreshTokenResponse;
import com.bidpatch.server.user.repository.RedisTokenRepository;
import com.bidpatch.server.user.repository.UserRepository;
import com.bidpatch.server.user.security.JwtTokens;
import com.bidpatch.server.user.security.JwtTokens.IssuedToken;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Service
@RequiredArgsConstructor
public class AuthTokenService {

	private final JwtTokens jwtTokens;
	private final RedisTokenRepository redisTokenRepository;
	private final UserRepository userRepository;

	public LoginResponse issueTokens(Long userId) {
		jwtTokens.requireConfigured();
		String version = redisTokenRepository.getOrCreateVersion(userId);
		IssuedToken accessToken = jwtTokens.issueAccess(userId, version);
		IssuedToken refreshToken = jwtTokens.issueRefresh(userId, version);
		if (!redisTokenRepository.saveRefreshToken(userId, version, hash(refreshToken.value()),
				JwtTokens.REFRESH_TTL.plus(JwtTokens.ACCESS_TTL))) {
			throw new ApplicationException(ErrorCode.AUTH_REQUIRED);
		}
		return new LoginResponse(accessToken.value(), refreshToken.value(), accessToken.expiresAt());
	}

	public RefreshTokenResponse refreshAccessToken(String refreshToken) {
		if (refreshToken == null || refreshToken.isBlank()) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST);
		}
		jwtTokens.requireConfigured();
		Jwt jwt;
		try {
			jwt = jwtTokens.decodeRefresh(refreshToken);
		} catch (JwtException ex) {
			throw new ApplicationException(ErrorCode.AUTH_REQUIRED);
		}
		Long userId = Long.valueOf(jwt.getSubject());
		String version = jwt.getClaimAsString("ver");
		if (!redisTokenRepository.hasRefreshToken(userId, version, hash(refreshToken))
				|| !userRepository.existsById(userId)) {
			throw new ApplicationException(ErrorCode.AUTH_REQUIRED);
		}
		IssuedToken accessToken = jwtTokens.issueAccess(userId, version);
		return new RefreshTokenResponse(accessToken.value(), accessToken.expiresAt());
	}

	public void revokeTokens(Long userId, String version) {
		redisTokenRepository.revoke(userId, version);
	}

	private String hash(String token) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is unavailable", ex);
		}
	}
}
