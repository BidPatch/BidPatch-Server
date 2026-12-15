package com.bidpatch.server.user.dto;

import java.time.Instant;

public record LoginResponse(String accessToken, String refreshToken, Instant expiresAt) {}
