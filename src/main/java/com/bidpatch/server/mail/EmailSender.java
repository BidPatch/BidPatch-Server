package com.bidpatch.server.mail;

import com.bidpatch.server.mail.exception.EmailDeliveryException;

/**
 * 메일 발송 계층. 회원가입 인증과 이후 이메일 알림이 같은 인터페이스를 사용한다.
 * 발송에 실패하면 {@link EmailDeliveryException}을 던진다.
 */
public interface EmailSender {
	void send(EmailMessage message);

	/** SMTP와 대역 사이에서 대기 중인 메일이 다른 방식으로 발송되지 않게 구분한다. */
	default boolean isLive() {
		return false;
	}
}
