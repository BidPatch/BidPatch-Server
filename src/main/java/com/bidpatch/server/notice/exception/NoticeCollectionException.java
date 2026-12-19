package com.bidpatch.server.notice.exception;

public class NoticeCollectionException extends RuntimeException {
	private final String code;
	private final boolean retryable;

	public NoticeCollectionException(String code, String message, boolean retryable) {
		this(code, message, retryable, null);
	}

	public NoticeCollectionException(String code, String message, boolean retryable, Throwable cause) {
		super(message, cause);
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
