package com.bidpatch.server.user.security;

import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.user.repository.RedisTokenRepository;
import com.bidpatch.server.user.web.AuthCookieSupport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;
import java.util.UUID;

@Configuration
class ApiSecurity {
	@Bean
	SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, JwtTokens jwtTokens,
			RedisTokenRepository redisTokenRepository, AuthCookieSupport authCookieSupport) throws Exception {
		CorsConfiguration cors = new CorsConfiguration();
		cors.setAllowedOrigins(authCookieSupport.allowedOrigins());
		cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
		cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", AuthCookieSupport.CLIENT_HEADER));
		cors.setAllowCredentials(true);
		UrlBasedCorsConfigurationSource corsSource = new UrlBasedCorsConfigurationSource();
		corsSource.registerCorsConfiguration("/api/v1/**", cors);

		return http.securityMatcher("/api/v1/**")
				.cors(config -> config.configurationSource(corsSource))
				.csrf(AbstractHttpConfigurer::disable)
				.requestCache(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.sessionManagement(config -> config.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(config -> config
						.requestMatchers(HttpMethod.POST, "/api/v1/auth/signup", "/api/v1/auth/login",
								"/api/v1/auth/refresh", "/api/v1/auth/email-verifications",
								"/api/v1/auth/email-verifications/verify").permitAll()
						.anyRequest().authenticated())
				.oauth2ResourceServer(config -> config
						.jwt(jwt -> jwt.decoder(jwtTokens::decodeAccess).jwtAuthenticationConverter(token -> {
							Long userId = Long.valueOf(token.getSubject());
							String version = token.getClaimAsString("ver");
							try {
								if (!redisTokenRepository.hasVersion(userId, version)) {
									throw new OAuth2AuthenticationException(new OAuth2Error("invalid_token"));
								}
							} catch (DataAccessException ex) {
								throw new OAuth2AuthenticationException(new OAuth2Error("temporarily_unavailable"), ex);
							}
							return new JwtAuthenticationToken(token, new AuthenticatedUser(userId, version), List.of());
						}))
						.authenticationEntryPoint((request, response, error) -> {
							boolean unavailable = error instanceof OAuth2AuthenticationException auth
									&& "temporarily_unavailable".equals(auth.getError().getErrorCode());
							ErrorCode errorCode = unavailable ? ErrorCode.SERVICE_UNAVAILABLE : ErrorCode.AUTH_REQUIRED;
							int status = errorCode.getStatus().value();
							String code = errorCode.getCode();
							String title = errorCode.getStatus().getReasonPhrase();
							response.setStatus(status);
							response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
							response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
							if (!unavailable) {
								response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
							}
							response.getWriter().write("""
									{"status":%d,"code":"%s","title":"%s","requestId":"%s"}
									""".formatted(status, code, title, UUID.randomUUID()));
						}))
				.build();
	}
}
