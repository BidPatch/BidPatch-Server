package com.bidpatch.server.user.dto;

public record EmailVerificationConfirmRequest(String email, String code) {}
