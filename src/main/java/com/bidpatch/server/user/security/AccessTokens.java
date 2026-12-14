package com.bidpatch.server.user.security;

import com.bidpatch.server.user.dto.SessionResponse;
import com.bidpatch.server.user.service.UserException;
import com.bidpatch.server.user.service.AuthSessionService;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;

import javax.crypto.spec.SecretKeySpec;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Component
public class AccessTokens {
	private static final String AUDIENCE = "bidpatch-api";
	private final String issuer;
	private final JwtEncoder encoder;
	private final JwtDecoder decoder;

	public AccessTokens(@Value("${BIDPATCH_JWT_SECRET:}") String secret,
			@Value("${BIDPATCH_JWT_ISSUER:bidpatch-local}") String issuer, Environment environment) {
		this.issuer = issuer;
		if (secret.isBlank() && !environment.acceptsProfiles(Profiles.of("prod"))) {
			this.encoder = null;
			this.decoder = null;
			return;
		}
		byte[] bytes = Base64.getDecoder().decode(secret);
		if (bytes.length < 32) {
			throw new IllegalArgumentException("BIDPATCH_JWT_SECRET must contain at least 32 Base64-encoded bytes");
		}
		if (environment.acceptsProfiles(Profiles.of("prod")) && "bidpatch-local".equals(issuer)) {
			throw new IllegalArgumentException("Set BIDPATCH_JWT_ISSUER for the production environment");
		}
		SecretKeySpec key = new SecretKeySpec(bytes, "HmacSHA256");
		this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
		NimbusJwtDecoder nimbus = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
		nimbus.setJwtValidator(this::validate);
		this.decoder = nimbus;
	}

	public void requireConfigured() {
		if (encoder == null) {
			throw new UserException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
					"인증 서비스를 사용할 수 없습니다.");
		}
	}

	public Jwt decode(String encoded) {
		if (decoder == null) {
			throw new JwtException("Authentication is not configured");
		}
		return decoder.decode(encoded);
	}

	public SessionResponse issue(AuthSessionService.Grant grant) {
		requireConfigured();
		Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		Instant expiresAt = now.plus(AuthSessionService.ACCESS_TTL);
		if (grant.sessionExpiresAt().isBefore(expiresAt)) {
			expiresAt = grant.sessionExpiresAt();
		}
		if (!expiresAt.isAfter(now)) {
			throw UserException.authRequired();
		}
		JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(AUDIENCE))
				.subject(grant.user().id()).id(UUID.randomUUID().toString())
				.claim("sid", grant.sessionId()).issuedAt(now).expiresAt(expiresAt).build();
		JwsHeader headers = JwsHeader.with(MacAlgorithm.HS256).build();
		return new SessionResponse(grant.user(), encoder.encode(JwtEncoderParameters.from(headers, claims)).getTokenValue(),
				expiresAt);
	}

	private OAuth2TokenValidatorResult validate(Jwt jwt) {
		Instant now = Instant.now();
		Instant issued = jwt.getIssuedAt();
		Instant expires = jwt.getExpiresAt();
		if (issuer.equals(jwt.getClaimAsString("iss")) && jwt.getAudience() != null
				&& jwt.getAudience().contains(AUDIENCE)
				&& issued != null && expires != null && !issued.isAfter(now) && now.isBefore(expires)
				&& issued.isBefore(expires) && !expires.isAfter(issued.plus(AuthSessionService.ACCESS_TTL))
				&& (jwt.getNotBefore() == null || !jwt.getNotBefore().isAfter(now))
				&& validUserId(jwt.getSubject()) && validUuid(jwt.getId()) && validUuid(jwt.getClaimAsString("sid"))) {
			return OAuth2TokenValidatorResult.success();
		}
		return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
	}

	private boolean validUserId(String subject) {
		try {
			return subject != null && Long.parseLong(subject) > 0
					&& Long.toString(Long.parseLong(subject)).equals(subject);
		} catch (NumberFormatException ex) {
			return false;
		}
	}

	private boolean validUuid(String value) {
		try {
			return value != null && UUID.fromString(value).toString().equals(value);
		} catch (IllegalArgumentException ex) {
			return false;
		}
	}
}
