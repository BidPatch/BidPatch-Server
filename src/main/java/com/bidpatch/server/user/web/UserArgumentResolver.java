package com.bidpatch.server.user.web;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.AuthenticatedUser;
import com.bidpatch.server.user.security.User;
import com.bidpatch.server.user.service.UserService;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

@Component
@RequiredArgsConstructor
public class UserArgumentResolver implements HandlerMethodArgumentResolver {

	private final UserService userService;

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		Class<?> parameterType = parameter.getParameterType();
		return parameter.hasParameterAnnotation(User.class)
				&& (parameterType == UserSummary.class || parameterType == AuthenticatedUser.class);
	}

	@Override
	public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
			NativeWebRequest request, WebDataBinderFactory binderFactory) {
		Principal principal = request.getUserPrincipal();
		if (!(principal instanceof Authentication authentication) || !authentication.isAuthenticated()
				|| !(authentication.getPrincipal() instanceof AuthenticatedUser authenticatedUser)) {
			throw new ApplicationException(ErrorCode.AUTH_REQUIRED);
		}
		if (parameter.getParameterType() == AuthenticatedUser.class) {
			return authenticatedUser;
		}
		return userService.getUserSummary(authenticatedUser.userId());
	}
}
