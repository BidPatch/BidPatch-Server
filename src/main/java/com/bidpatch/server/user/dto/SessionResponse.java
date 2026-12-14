package com.bidpatch.server.user.dto;

import java.time.Instant;

public record SessionResponse(UserSummary user, String accessToken, Instant expiresAt) {}
