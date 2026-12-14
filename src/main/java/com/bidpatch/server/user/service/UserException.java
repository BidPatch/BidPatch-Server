package com.bidpatch.server.user.service;

import org.springframework.http.HttpStatus;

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

	public HttpStatus status() { return status; }
	public String code() { return code; }
	public Long retryAfter() { return retryAfter; }

	public static UserException invalidRequest() {
		return new UserException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력한 내용을 확인해 주세요.");
	}

	public static UserException authRequired() {
		return new UserException(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인이 필요합니다.");
	}
}
