package com.bidpatch.server.user.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserServiceConfigurationTest {

	@Test
	void rejectsOptionalEmailVerificationInProduction() {
		MockEnvironment production = new MockEnvironment();
		production.setActiveProfiles("prod");

		assertThatThrownBy(() -> new UserService(null, null, null, null, null, null, null, false, production, null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("bidpatch.auth.email-verification.required");
	}

	@Test
	void allowsOptionalEmailVerificationOutsideProduction() {
		assertThatCode(() -> new UserService(null, null, null, null, null, null, null, false, new MockEnvironment(), null))
				.doesNotThrowAnyException();
	}
}
