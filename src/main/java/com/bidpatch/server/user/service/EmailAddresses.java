package com.bidpatch.server.user.service;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 가입·로그인·이메일 인증이 같은 규칙으로 이메일을 정규화한다(앞뒤 공백 제거, 소문자, 254자 이하, 형식 검사).
 */
@Component
@RequiredArgsConstructor
public class EmailAddresses {

	private record EmailInput(@NotBlank @Email String value) {}

	private final Validator validator;

	public String normalize(String input) {
		String normalized = input == null ? "" : input.strip().toLowerCase(Locale.ROOT);
		if (normalized.length() > 254 || !validator.validate(new EmailInput(normalized)).isEmpty()) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST);
		}
		return normalized;
	}
}
