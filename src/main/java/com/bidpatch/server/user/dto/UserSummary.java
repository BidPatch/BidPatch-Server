package com.bidpatch.server.user.dto;

import com.bidpatch.server.user.domain.User;

public record UserSummary(String id, String name, String email) {
	public static UserSummary from(User user) {
		return new UserSummary(user.getId().toString(), user.getName(), user.getEmail());
	}
}
