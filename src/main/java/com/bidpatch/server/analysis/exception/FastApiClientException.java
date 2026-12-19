package com.bidpatch.server.analysis.exception;

import com.bidpatch.server.shared.domain.FailureDetails;
import java.util.Objects;

public class FastApiClientException extends RuntimeException {

	public enum Kind {
		TRANSIENT,
		NOT_FOUND,
		CONFLICT,
		REJECTED,
		INVALID_RESPONSE
	}

	private final Kind kind;
	private final String code;
	private final boolean retryable;

	public FastApiClientException(Kind kind, String code, String message, boolean retryable) {
		this(kind, code, message, retryable, null);
	}

	public FastApiClientException(Kind kind, String code, String message, boolean retryable, Throwable cause) {
		super(message, cause);
		this.kind = Objects.requireNonNull(kind, "kind");
		this.code = Objects.requireNonNull(code, "code");
		this.retryable = retryable;
	}

	public Kind kind() {
		return kind;
	}

	public String code() {
		return code;
	}

	public boolean retryable() {
		return retryable;
	}

	public FailureDetails toFailureDetails() {
		return new FailureDetails(code, getMessage(), retryable);
	}
}
