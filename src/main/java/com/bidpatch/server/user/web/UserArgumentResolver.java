package com.bidpatch.server.user.web;

import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.security.User;
import com.bidpatch.server.user.service.UserException;
import com.bidpatch.server.user.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.security.Principal;

@Component
@RequiredArgsConstructor
class UserArgumentResolver implements HandlerMethodArgumentResolver {

	private final UserService userService;

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		return parameter.hasParameterAnnotation(User.class) && parameter.getParameterType() == UserSummary.class;
	}

	@Override
	public UserSummary resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
			NativeWebRequest request, WebDataBinderFactory binderFactory) {
		Principal principal = request.getUserPrincipal();
		if (!(principal instanceof JwtAuthenticationToken authentication) || !authentication.isAuthenticated()
				|| !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
			throw UserException.authRequired();
		}
		return userService.getUserSummary(user.userId());
	}
}
