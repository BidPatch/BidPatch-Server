package com.bidpatch.server.analysis.client;

/** An HTTP or protocol failure when communicating with the review Agent. */
public final class ReviewAgentException extends RuntimeException {

	private final String code;
	private final boolean retryable;

	public ReviewAgentException(String code, String message, boolean retryable) {
		super(message);
		this.code = code;
		this.retryable = retryable;
	}

	public String code() {
		return code;
	}

	public boolean retryable() {
		return retryable;
	}
}
