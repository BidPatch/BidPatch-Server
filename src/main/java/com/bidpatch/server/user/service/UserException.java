package com.bidpatch.server.user.service;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public final class UserException extends RuntimeException {
	private final HttpStatus status;
	private final String code;
	private final Long retryAfter;
	private final Integer remainingAttempts;

	public UserException(HttpStatus status, String code, String detail) {
		this(status, code, detail, null);
	}

	public UserException(HttpStatus status, String code, String detail, Long retryAfter) {
		this(status, code, detail, retryAfter, null);
	}

	private UserException(HttpStatus status, String code, String detail, Long retryAfter, Integer remainingAttempts) {
		super(detail);
		this.status = status;
		this.code = code;
		this.retryAfter = retryAfter;
		this.remainingAttempts = remainingAttempts;
	}

	public static UserException verificationCodeMismatch(int remainingAttempts) {
		return new UserException(HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_CODE_MISMATCH",
				"인증코드가 일치하지 않습니다.", null, remainingAttempts);
	}

	public static UserException invalidRequest() {
		return new UserException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력한 내용을 확인해 주세요.");
	}

	public static UserException authRequired() {
		return new UserException(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인이 필요합니다.");
	}

	public static UserException duplicateEmail() {
		return new UserException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "이미 가입된 이메일입니다.");
	}

	public static UserException forbidden(String detail) {
		return new UserException(HttpStatus.FORBIDDEN, "FORBIDDEN", detail);
	}
}
