package com.bidpatch.server.mail;

import com.bidpatch.server.mail.exception.EmailDeliveryException;

/**
 * 메일 발송 계층. 회원가입 인증과 이후 이메일 알림이 같은 인터페이스를 사용한다.
 * 발송에 실패하면 {@link EmailDeliveryException}을 던진다.
 */
public interface EmailSender {
	void send(EmailMessage message);
}
