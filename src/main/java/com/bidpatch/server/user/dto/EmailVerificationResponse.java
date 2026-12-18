package com.bidpatch.server.user.dto;

import java.time.Instant;

public record EmailVerificationResponse(String email, Instant expiresAt, Instant resendAvailableAt) {}
