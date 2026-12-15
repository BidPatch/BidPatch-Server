package com.bidpatch.server.notice.g2b;

public class NoticeCollectionException extends RuntimeException {
	private final String code;
	private final boolean retryable;

	public NoticeCollectionException(String code, String message, boolean retryable) {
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
