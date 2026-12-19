package com.bidpatch.server.shared.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * A business error answered as a {@code ProblemDetail} by {@link GlobalExceptionHandler}.
 * Background failures that never reach HTTP (collection, analysis, mail delivery) keep their own exceptions.
 */
@Getter
public class ApplicationException extends RuntimeException {
	private final ErrorCode errorCode;
	/** Seconds for the {@code Retry-After} header, or {@code null}. */
	private final Long retryAfter;
	/** Remaining verification attempts added to the response, or {@code null}. */
	private final Integer remainingAttempts;

	public ApplicationException(ErrorCode errorCode) {
		this(errorCode, errorCode.getMessage());
	}

	public ApplicationException(ErrorCode errorCode, String message) {
		this(errorCode, message, null, null, null);
	}

	public ApplicationException(ErrorCode errorCode, Throwable cause) {
		this(errorCode, errorCode.getMessage(), cause);
	}

	public ApplicationException(ErrorCode errorCode, String message, Throwable cause) {
		this(errorCode, message, null, null, cause);
	}

	private ApplicationException(ErrorCode errorCode, String message, Long retryAfter, Integer remainingAttempts,
			Throwable cause) {
		super(message, cause);
		this.errorCode = errorCode;
		this.retryAfter = retryAfter;
		this.remainingAttempts = remainingAttempts;
	}

	public static ApplicationException withRetryAfter(ErrorCode errorCode, long retryAfterSeconds) {
		return new ApplicationException(errorCode, errorCode.getMessage(), retryAfterSeconds, null, null);
	}

	public static ApplicationException withRemainingAttempts(ErrorCode errorCode, int remainingAttempts) {
		return new ApplicationException(errorCode, errorCode.getMessage(), null, remainingAttempts, null);
	}

	public HttpStatus getStatus() {
		return errorCode.getStatus();
	}

	public String getCode() {
		return errorCode.getCode();
	}
}
