package com.bidpatch.server.tracking.service;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public final class TrackedNoticeException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	public TrackedNoticeException(HttpStatus status, String code, String detail) {
		super(detail);
		this.status = status;
		this.code = code;
	}

	public static TrackedNoticeException notFound() {
		return new TrackedNoticeException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "추적 공고를 찾을 수 없습니다.");
	}
}
