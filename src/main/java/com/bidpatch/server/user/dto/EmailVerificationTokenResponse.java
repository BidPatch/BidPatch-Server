package com.bidpatch.server.user.dto;

import java.time.Instant;

public record EmailVerificationTokenResponse(String email, String verificationToken, Instant expiresAt) {}
