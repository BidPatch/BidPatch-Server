package com.bidpatch.server.submission.review.service;

import org.springframework.http.HttpStatus;

public class ReviewException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	private ReviewException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static ReviewException invalidRequest(String message) {
		return new ReviewException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
	}

	public static ReviewException notFound() {
		return new ReviewException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "요청한 리소스를 찾을 수 없습니다.");
	}

	public static ReviewException checklistNotReady() {
		return checklistNotReady("최신 공고의 체크리스트가 아직 준비되지 않았습니다.");
	}

	public static ReviewException checklistNotReady(String message) {
		return new ReviewException(HttpStatus.CONFLICT, "CHECKLIST_NOT_READY", message);
	}

	public static ReviewException noUploadedDocuments() {
		return new ReviewException(HttpStatus.CONFLICT, "NO_UPLOADED_DOCUMENTS", "검토할 업로드 서류가 없습니다.");
	}

	public HttpStatus getStatus() {
		return status;
	}

	public String getCode() {
		return code;
	}
}
