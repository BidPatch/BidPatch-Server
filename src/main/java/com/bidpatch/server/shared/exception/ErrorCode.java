package com.bidpatch.server.shared.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * Error codes of the public API. {@code code} is the {@code ProblemDetail} {@code code} property that clients
 * read, so an existing value must not be renamed. {@code message} is the default {@code detail}; a thrower may
 * pass a more specific one.
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {
	// Common
	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력한 내용을 확인해 주세요."),
	RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "요청한 리소스를 찾을 수 없습니다."),
	IDEMPOTENCY_KEY_CONFLICT(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
			"같은 Idempotency-Key로 다른 요청이 전달되었습니다."),
	RATE_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED", "잠시 후 다시 시도해 주세요."),
	SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "잠시 후 다시 시도해 주세요."),

	// Account and authentication
	AUTH_REQUIRED(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인이 필요합니다."),
	INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호를 확인해 주세요."),
	FORBIDDEN(HttpStatus.FORBIDDEN, "FORBIDDEN", "요청을 처리할 권한이 없습니다."),
	EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "이미 가입된 이메일입니다."),
	EMAIL_VERIFICATION_REQUIRED(HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_REQUIRED", "이메일 인증을 완료해 주세요."),
	EMAIL_VERIFICATION_CODE_MISMATCH(HttpStatus.BAD_REQUEST, "EMAIL_VERIFICATION_CODE_MISMATCH",
			"인증코드가 일치하지 않습니다."),
	EMAIL_VERIFICATION_EXPIRED(HttpStatus.GONE, "EMAIL_VERIFICATION_EXPIRED",
			"인증코드가 만료되었습니다. 인증코드를 다시 받아 주세요."),
	EMAIL_VERIFICATION_ATTEMPTS_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "EMAIL_VERIFICATION_ATTEMPTS_EXCEEDED",
			"인증코드 입력 횟수를 초과했습니다. 인증코드를 다시 받아 주세요."),
	EMAIL_DECISION_CONFLICT(HttpStatus.CONFLICT, "EMAIL_DECISION_CONFLICT",
			"메일 상태가 변경되었거나 처리할 수 없습니다. 최신 상태를 확인해 주세요."),
	MAIL_DELIVERY_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_DELIVERY_FAILED",
			"인증 메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요."),

	// Notice import
	G2B_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "G2B_NOT_CONFIGURED", "조달청 OpenAPI 인증키를 서버에 설정해 주세요."),

	// Documents
	FILE_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "파일 용량은 최대 300MB까지 업로드할 수 있습니다."),
	UNSUPPORTED_FILE_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FILE_TYPE", "유효한 PDF 파일만 업로드할 수 있습니다."),
	DOCUMENT_NOT_CURRENT(HttpStatus.CONFLICT, "DOCUMENT_NOT_CURRENT", "이미 보완되었거나 삭제된 서류는 교체할 수 없습니다."),

	// Reviews and submission marks
	SUBMISSION_CHANGED(HttpStatus.CONFLICT, "SUBMISSION_CHANGED", "공고 버전이 변경되었습니다. 최신 공고의 제출 상태를 확인해 주세요."),
	CHECKLIST_NOT_READY(HttpStatus.CONFLICT, "CHECKLIST_NOT_READY", "최신 공고의 체크리스트가 아직 준비되지 않았습니다."),
	NO_UPLOADED_DOCUMENTS(HttpStatus.CONFLICT, "NO_UPLOADED_DOCUMENTS", "검토할 업로드 서류가 없습니다."),
	OFFICIAL_REVISION_REQUIRED(HttpStatus.CONFLICT, "OFFICIAL_REVISION_REQUIRED",
			"공식 차수가 확인되지 않아 제출 완료를 표시할 수 없습니다.");

	private final HttpStatus status;
	private final String code;
	private final String message;
}
