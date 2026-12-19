package com.bidpatch.server.user.web;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.user.security.JwtTokens;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

@Component
public class AuthCookieSupport {

	public static final String CLIENT_HEADER = "X-BidPatch-Client";
	public static final String WEB_CLIENT_VALUE = "web";
	public static final String REFRESH_COOKIE_NAME = "bidpatch_refresh";
	private static final String AUTH_COOKIE_PATH = "/api/v1/auth";

	private final List<String> allowedOrigins;
	private final boolean cookieSecure;

	public AuthCookieSupport(@Value("${BIDPATCH_WEB_ORIGIN:}") String webOrigin,
			@Value("${BIDPATCH_API_ORIGINS:}") String apiOrigins,
			@Value("${BIDPATCH_AUTH_COOKIE_SECURE:false}") boolean cookieSecure) {
		this.allowedOrigins = Stream.concat(Stream.of(webOrigin), Arrays.stream(apiOrigins.split(",")))
				.map(String::strip)
				.filter(origin -> !origin.isEmpty() && !origin.equals("*"))
				.distinct()
				.toList();
		this.cookieSecure = cookieSecure;
	}

	public List<String> allowedOrigins() {
		return allowedOrigins;
	}

	public boolean isWebClient(HttpServletRequest request) {
		String header = request.getHeader(CLIENT_HEADER);
		if (header == null || header.isBlank()) {
			return false;
		}
		if (WEB_CLIENT_VALUE.equals(header.strip())) {
			return true;
		}
		throw new ApplicationException(ErrorCode.INVALID_REQUEST);
	}

	public void requireAllowedWebOrigin(HttpServletRequest request) {
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		if (origin == null || origin.isBlank() || !allowedOrigins.contains(origin.strip())) {
			throw new ApplicationException(ErrorCode.FORBIDDEN, "허용되지 않은 웹 요청 출처입니다.");
		}
	}

	public Optional<String> extractRefreshCookie(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies == null) {
			return Optional.empty();
		}
		for (Cookie cookie : cookies) {
			if (REFRESH_COOKIE_NAME.equals(cookie.getName())) {
				return Optional.ofNullable(cookie.getValue());
			}
		}
		return Optional.empty();
	}

	public String issueRefreshCookie(String refreshToken) {
		return ResponseCookie.from(REFRESH_COOKIE_NAME, refreshToken)
				.httpOnly(true)
				.secure(cookieSecure)
				.sameSite("Lax")
				.path(AUTH_COOKIE_PATH)
				.maxAge(JwtTokens.REFRESH_TTL)
				.build()
				.toString();
	}

	public String clearRefreshCookie() {
		return ResponseCookie.from(REFRESH_COOKIE_NAME, "")
				.httpOnly(true)
				.secure(cookieSecure)
				.sameSite("Lax")
				.path(AUTH_COOKIE_PATH)
				.maxAge(Duration.ZERO)
				.build()
				.toString();
	}
}
