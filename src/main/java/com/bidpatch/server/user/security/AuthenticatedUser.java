package com.bidpatch.server.user.security;

public record AuthenticatedUser(Long userId, String sessionVersion) {}
