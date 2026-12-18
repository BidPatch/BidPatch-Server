package com.bidpatch.server.submission.completion.service;

import org.springframework.http.HttpStatus;

public class SubmissionStatusException extends RuntimeException {

	private final HttpStatus status;
	private final String code;

	private SubmissionStatusException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static SubmissionStatusException invalidRequest(String message) {
		return new SubmissionStatusException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
	}

	public static SubmissionStatusException notFound() {
		return new SubmissionStatusException(
				HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "요청한 리소스를 찾을 수 없습니다.");
	}

	public static SubmissionStatusException officialRevisionRequired() {
		return new SubmissionStatusException(
				HttpStatus.CONFLICT, "OFFICIAL_REVISION_REQUIRED", "공식 차수가 확인되지 않아 제출 완료를 표시할 수 없습니다.");
	}

	public static SubmissionStatusException checklistNotReady() {
		return new SubmissionStatusException(
				HttpStatus.CONFLICT, "CHECKLIST_NOT_READY", "체크리스트가 준비된 후에 제출 완료를 표시할 수 있습니다.");
	}

	public HttpStatus getStatus() {
		return status;
	}

	public String getCode() {
		return code;
	}
}
