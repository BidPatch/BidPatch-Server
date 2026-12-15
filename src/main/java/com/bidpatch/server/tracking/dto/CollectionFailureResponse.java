package com.bidpatch.server.tracking.dto;

import com.bidpatch.server.shared.domain.FailureDetails;

public record CollectionFailureResponse(String code, String message, boolean retryable) {

	public static CollectionFailureResponse from(FailureDetails failure) {
		return failure == null ? null : new CollectionFailureResponse(failure.code(), failure.detail(), failure.retryable());
	}
}
