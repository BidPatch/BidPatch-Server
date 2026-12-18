package com.bidpatch.server.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code bidpatch.mail.enabled=false}일 때 SMTP 대신 사용한다. 로컬·CI에서 메일 본문을 서버 로그로 확인한다.
 */
class LoggingEmailSender implements EmailSender {

	private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

	@Override
	public void send(EmailMessage message) {
		log.info("Mail delivery disabled; to={} subject={}\n{}", mask(message.to()), message.subject(),
				message.textBody());
	}

	static String mask(String address) {
		int at = address.indexOf('@');
		if (at <= 0) {
			return "***";
		}
		return address.charAt(0) + "***" + address.substring(at);
	}
}
