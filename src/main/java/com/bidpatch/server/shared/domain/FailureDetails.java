package com.bidpatch.server.shared.domain;

public record FailureDetails(String code, String detail, boolean retryable) {
}
