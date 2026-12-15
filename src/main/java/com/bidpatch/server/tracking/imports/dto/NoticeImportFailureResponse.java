package com.bidpatch.server.tracking.imports.dto;

import com.bidpatch.server.shared.domain.FailureDetails;

public record NoticeImportFailureResponse(String code, String message, boolean retryable) {

	public static NoticeImportFailureResponse from(FailureDetails failure) {
		return failure == null ? null : new NoticeImportFailureResponse(failure.code(), failure.detail(), failure.retryable());
	}
}
