package com.bidpatch.server.user.dto;

public record SignupRequest(String name, String email, String password, String verificationToken) {}
