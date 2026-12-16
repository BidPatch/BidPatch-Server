package com.bidpatch.server.notice.checklist.service;

import org.springframework.http.HttpStatus;

public class ChecklistException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	private ChecklistException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static ChecklistException invalidRequest(String message) {
		return new ChecklistException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
	}

	public static ChecklistException notFound() {
		return new ChecklistException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "요청한 리소스를 찾을 수 없습니다.");
	}

	public HttpStatus getStatus() {
		return status;
	}

	public String getCode() {
		return code;
	}
}
