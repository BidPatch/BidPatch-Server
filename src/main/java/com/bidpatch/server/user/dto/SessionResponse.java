package com.bidpatch.server.user.dto;

import java.time.Instant;

public record SessionResponse(UserResponse.Account user, String accessToken, Instant expiresAt) {}
