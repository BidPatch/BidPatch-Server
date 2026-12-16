package com.bidpatch.server.user.service;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public final class UserException extends RuntimeException {
	private final HttpStatus status;
	private final String code;
	private final Long retryAfter;

	public UserException(HttpStatus status, String code, String detail) {
		this(status, code, detail, null);
	}

	public UserException(HttpStatus status, String code, String detail, Long retryAfter) {
		super(detail);
		this.status = status;
		this.code = code;
		this.retryAfter = retryAfter;
	}

	public static UserException invalidRequest() {
		return new UserException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력한 내용을 확인해 주세요.");
	}

	public static UserException authRequired() {
		return new UserException(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인이 필요합니다.");
	}

	public static UserException forbidden(String detail) {
		return new UserException(HttpStatus.FORBIDDEN, "FORBIDDEN", detail);
	}
}
