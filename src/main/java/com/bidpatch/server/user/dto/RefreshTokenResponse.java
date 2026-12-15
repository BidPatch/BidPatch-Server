package com.bidpatch.server.user.dto;

import java.time.Instant;

public record RefreshTokenResponse(String accessToken, Instant expiresAt) {}
