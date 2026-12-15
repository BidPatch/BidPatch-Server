package com.bidpatch.server.tracking.imports.service;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public final class NoticeImportException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	public NoticeImportException(HttpStatus status, String code, String detail) {
		super(detail);
		this.status = status;
		this.code = code;
	}

	public static NoticeImportException invalidRequest() {
		return new NoticeImportException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
				"공고번호, 차수와 가져오기 요청 키를 확인해 주세요.");
	}

	public static NoticeImportException idempotencyConflict() {
		return new NoticeImportException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
				"같은 요청 키에 다른 공고 목록을 보낼 수 없습니다.");
	}

	public static NoticeImportException userNotFound() {
		return new NoticeImportException(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "BidPatch에 다시 로그인해 주세요.");
	}

	public static NoticeImportException notFound() {
		return new NoticeImportException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "가져오기 결과를 찾을 수 없습니다.");
	}

	public static NoticeImportException g2bNotConfigured() {
		return new NoticeImportException(HttpStatus.SERVICE_UNAVAILABLE, "G2B_NOT_CONFIGURED",
				"조달청 OpenAPI 인증키를 서버에 설정해 주세요.");
	}
}
