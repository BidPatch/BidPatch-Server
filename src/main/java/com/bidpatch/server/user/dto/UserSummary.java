package com.bidpatch.server.user.dto;

import com.bidpatch.server.user.domain.User;
import com.fasterxml.jackson.annotation.JsonIgnore;

public record UserSummary(String id, String name, String email) {
	public static UserSummary from(User user) {
		return new UserSummary(user.getId().toString(), user.getName(), user.getEmail());
	}

	@JsonIgnore
	public Long userId() {
		return Long.valueOf(id);
	}
}
