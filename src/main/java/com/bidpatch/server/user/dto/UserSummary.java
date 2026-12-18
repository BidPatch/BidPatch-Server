package com.bidpatch.server.user.dto;

import com.bidpatch.server.user.domain.User;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.time.Instant;

public record UserSummary(
		String id,
		String name,
		String email,
		Instant emailVerifiedAt,
		boolean emailNotificationsEnabled
) {
	public static UserSummary from(User user) {
		return new UserSummary(user.getId().toString(), user.getName(), user.getEmail(), user.getEmailVerifiedAt(),
				user.isEmailNotificationsEnabled());
	}

	@JsonIgnore
	public Long userId() {
		return Long.valueOf(id);
	}
}
