package com.bidpatch.server.user.web;

import com.bidpatch.server.user.dto.SessionResponse;
import com.bidpatch.server.user.service.UserException;
import com.bidpatch.server.user.service.UserService.IssuedSession;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;
import org.springframework.web.util.WebUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

@Component
@RequestScope
public class AuthHttpSupport {

	public static final String WEB_CLIENT_HEADER = "X-BidPatch-Client";
	private static final String REFRESH_COOKIE = "__Secure-bidpatch-refresh";
	private static final String AUTH_PATH = "/api/v1/auth";

	private final HttpServletRequest request;
	private final String webOrigin;

	public AuthHttpSupport(HttpServletRequest request, @Value("${BIDPATCH_WEB_ORIGIN:}") String webOrigin) {
		this.request = request;
		this.webOrigin = webOrigin;
	}

	public String clientAddress() {
		return request.getRemoteAddr();
	}

	public boolean loginUsesCookie() {
		boolean webClient = isWebClient(request);
		if (webClient) {
			requireWebOrigin();
		}
		return webClient;
	}

	public boolean isWebClient() {
		return isWebClient(request);
	}

	public static boolean isWebClient(HttpServletRequest request) {
		return "web".equals(singleHeader(request, WEB_CLIENT_HEADER));
	}

	public String webRefreshToken() {
		if (!isWebClient()) {
			throw webOriginNotAllowed();
		}
		requireWebOrigin();
		Cookie cookie = WebUtils.getCookie(request, REFRESH_COOKIE);
		return cookie == null ? null : cookie.getValue();
	}

	public String bearerSessionId() {
		if (!(request.getUserPrincipal() instanceof JwtAuthenticationToken authentication)
				|| !authentication.isAuthenticated()) {
			throw UserException.authRequired();
		}
		return authentication.getToken().getClaimAsString("sid");
	}

	public ResponseEntity<SessionResponse> sessionResponse(IssuedSession session) {
		ResponseEntity.BodyBuilder response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
		if (session.refreshToken() != null) {
			long seconds = Math.max(1, Duration.between(Instant.now(), session.sessionExpiresAt()).toSeconds());
			response.header(HttpHeaders.SET_COOKIE, cookie(session.refreshToken(), seconds));
		}
		return response.body(session.response());
	}

	public String clearCookie() {
		return cookie("", 0);
	}

	private void requireWebOrigin() {
		if (webOrigin.isBlank() || !webOrigin.equals(singleHeader(request, HttpHeaders.ORIGIN))) {
			throw webOriginNotAllowed();
		}
	}

	private UserException webOriginNotAllowed() {
		return new UserException(HttpStatus.FORBIDDEN, "AUTH_ORIGIN_NOT_ALLOWED", "허용된 웹 요청이 아닙니다.");
	}

	private static String singleHeader(HttpServletRequest request, String name) {
		List<String> values = Collections.list(request.getHeaders(name));
		return values.size() == 1 ? values.getFirst() : null;
	}

	private String cookie(String value, long maxAge) {
		return ResponseCookie.from(REFRESH_COOKIE, value).httpOnly(true).secure(true).sameSite("Lax")
				.path(AUTH_PATH).maxAge(maxAge).build().toString();
	}
}
