package com.bidpatch.server.user.dto;

import com.bidpatch.server.user.domain.User;

public record UserResponse(Account user) {
	public record Account(String id, String name, String email) {}

	public static UserResponse from(User user) {
		return new UserResponse(new Account(user.getId().toString(), user.getName(), user.getEmail()));
	}
}
