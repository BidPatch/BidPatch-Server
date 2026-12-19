package com.bidpatch.server.notice.exception;

public class G2bLookupException extends RuntimeException {
	private final Reason reason;

	public G2bLookupException(Reason reason) {
		super(reason.message);
		this.reason = reason;
	}

	public String code() {
		return reason.name();
	}

	public boolean retryable() {
		return reason.retryable;
	}

	public enum Reason {
		CONFIGURATION_REQUIRED("조달청 OpenAPI 인증키를 설정해야 합니다.", false),
		AUTHENTICATION_FAILED("조달청 OpenAPI에서 인증 또는 접근을 거절했습니다.", false),
		UPSTREAM_UNAVAILABLE("조달청 OpenAPI에 일시적으로 연결할 수 없습니다.", true),
		INVALID_RESPONSE("조달청 OpenAPI 응답에서 공고 정보를 검증하지 못했습니다.", false),
		STALE_REVISION("조달청 OpenAPI가 확인하려는 차수보다 이전 자료를 반환했습니다.", true);

		private final String message;
		private final boolean retryable;

		Reason(String message, boolean retryable) {
			this.message = message;
			this.retryable = retryable;
		}
	}
}
