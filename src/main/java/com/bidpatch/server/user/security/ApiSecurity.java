package com.bidpatch.server.user.security;

import com.bidpatch.server.user.service.AuthSessionService;
import com.bidpatch.server.user.web.AuthHttpSupport;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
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
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

@Configuration
class ApiSecurity {
	@Bean
	SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, AccessTokens accessTokens, AuthSessionService authSessionService,
			@Value("${BIDPATCH_API_ORIGINS:}") String apiOrigins,
			@Value("${BIDPATCH_WEB_ORIGIN:}") String webOrigin) throws Exception {
		CorsConfiguration cors = new CorsConfiguration();
		cors.setAllowedOrigins(Stream.concat(Stream.of(webOrigin), Arrays.stream(apiOrigins.split(",")))
				.map(String::strip).filter(origin -> !origin.isEmpty() && !origin.equals("*")).distinct().toList());
		cors.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
		cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", AuthHttpSupport.WEB_CLIENT_HEADER));
		UrlBasedCorsConfigurationSource corsSource = new UrlBasedCorsConfigurationSource();
		corsSource.registerCorsConfiguration("/api/v1/**", cors);
		DefaultBearerTokenResolver resolver = new DefaultBearerTokenResolver();

		return http.securityMatcher("/api/v1/**")
				.cors(config -> config.configurationSource(corsSource))
				.csrf(AbstractHttpConfigurer::disable)
				.requestCache(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.sessionManagement(config -> config.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(config -> config
						.requestMatchers(HttpMethod.POST, "/api/v1/auth/signup", "/api/v1/auth/login",
								"/api/v1/auth/refresh", "/api/v1/auth/logout").permitAll()
						.anyRequest().authenticated())
				.oauth2ResourceServer(config -> config
						.bearerTokenResolver(request -> isWebAuthRequest(request) ? null : resolver.resolve(request))
						.jwt(jwt -> jwt.decoder(accessTokens::decode).jwtAuthenticationConverter(token -> {
							Long userId = Long.valueOf(token.getSubject());
							try {
								if (!authSessionService.isActive(token.getClaimAsString("sid"), userId)) {
									throw new OAuth2AuthenticationException(new OAuth2Error("invalid_token"));
								}
							} catch (DataAccessException ex) {
								throw new OAuth2AuthenticationException(new OAuth2Error("temporarily_unavailable"), ex);
							}
							return new JwtAuthenticationToken(token, new AuthenticatedUser(userId), List.of());
						}))
						.authenticationEntryPoint((request, response, error) -> {
							boolean unavailable = error instanceof OAuth2AuthenticationException auth
									&& "temporarily_unavailable".equals(auth.getError().getErrorCode());
							int status = unavailable ? 503 : 401;
							String code = unavailable ? "SERVICE_UNAVAILABLE" : "AUTH_REQUIRED";
							String title = unavailable ? "Service Unavailable" : "Unauthorized";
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

	private boolean isWebAuthRequest(HttpServletRequest request) {
		String path = request.getRequestURI().substring(request.getContextPath().length());
		return "POST".equals(request.getMethod()) && (path.equals("/api/v1/auth/refresh")
				|| (path.equals("/api/v1/auth/logout") && AuthHttpSupport.isWebClient(request)));
	}
}
