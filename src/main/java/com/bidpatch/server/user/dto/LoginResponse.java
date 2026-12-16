package com.bidpatch.server.user.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record LoginResponse(String accessToken, String refreshToken, Instant expiresAt) {

	public LoginResponse withoutRefreshToken() {
		return new LoginResponse(accessToken, null, expiresAt);
	}
}
