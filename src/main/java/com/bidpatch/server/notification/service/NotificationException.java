package com.bidpatch.server.notification.service;

import org.springframework.http.HttpStatus;

public class NotificationException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	private NotificationException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static NotificationException invalidRequest(String message) {
		return new NotificationException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
	}

	public static NotificationException notFound() {
		return new NotificationException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "알림을 찾을 수 없습니다.");
	}

	public HttpStatus getStatus() {
		return status;
	}

	public String getCode() {
		return code;
	}
}
