package com.bidpatch.server.user.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UserWebMvcConfigurationTests {

	@Test
	void resolvesClientIpFromTheServletAddress() throws Exception {
		List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
		new UserWebMvcConfiguration().addArgumentResolvers(resolvers);
		HandlerMethodArgumentResolver resolver = resolvers.getFirst();

		Method method = UserWebMvcConfigurationTests.class.getDeclaredMethod("endpoint", String.class, String.class);
		MethodParameter clientIp = new MethodParameter(method, 0);
		assertThat(resolver.supportsParameter(clientIp)).isTrue();
		assertThat(resolver.supportsParameter(new MethodParameter(method, 1))).isFalse();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setRemoteAddr("192.0.2.10");
		request.addHeader("X-Forwarded-For", "192.0.2.20");

		assertThat(resolver.resolveArgument(clientIp, null, new ServletWebRequest(request), null))
				.isEqualTo("192.0.2.10");
	}

	private void endpoint(@ClientIp String clientIp, String other) {
	}
}
