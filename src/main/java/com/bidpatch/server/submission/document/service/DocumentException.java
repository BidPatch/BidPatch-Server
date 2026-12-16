package com.bidpatch.server.submission.document.service;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public final class DocumentException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	public DocumentException(HttpStatus status, String code, String detail) {
		super(detail);
		this.status = status;
		this.code = code;
	}

	public static DocumentException invalidRequest(String detail) {
		return new DocumentException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", detail);
	}

	public static DocumentException notFound() {
		return new DocumentException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "요청한 서류 또는 추적 공고를 찾을 수 없습니다.");
	}

	public static DocumentException documentNotCurrent() {
		return new DocumentException(HttpStatus.CONFLICT, "DOCUMENT_NOT_CURRENT",
				"이미 보완되었거나 삭제된 서류는 교체할 수 없습니다.");
	}

	public static DocumentException idempotencyConflict() {
		return new DocumentException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
				"같은 Idempotency-Key로 다른 요청이 전달되었습니다.");
	}

	public static DocumentException fileTooLarge(String detail) {
		return new DocumentException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", detail);
	}

	public static DocumentException unsupportedFileType(String detail) {
		return new DocumentException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FILE_TYPE", detail);
	}

	public static DocumentException storageUnavailable() {
		return new DocumentException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
				"서류 파일을 저장할 수 없습니다. 잠시 후 다시 시도해 주세요.");
	}
}
