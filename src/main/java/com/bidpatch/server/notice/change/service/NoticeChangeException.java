package com.bidpatch.server.notice.change.service;

import org.springframework.http.HttpStatus;

public class NoticeChangeException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	private NoticeChangeException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static NoticeChangeException invalidRequest(String message) {
		return new NoticeChangeException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
	}

	public static NoticeChangeException notFound() {
		return new NoticeChangeException(
				HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "요청한 리소스를 찾을 수 없습니다.");
	}

	public HttpStatus getStatus() {
		return status;
	}

	public String getCode() {
		return code;
	}
}
