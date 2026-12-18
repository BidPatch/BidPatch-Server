package com.bidpatch.server.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;

class SmtpEmailSender implements EmailSender {

	private final JavaMailSender javaMailSender;
	private final String from;
	private final String fromName;

	SmtpEmailSender(JavaMailSender javaMailSender, String from, String fromName) {
		this.javaMailSender = javaMailSender;
		this.from = from;
		this.fromName = fromName;
	}

	@Override
	public void send(EmailMessage message) {
		try {
			MimeMessage mime = javaMailSender.createMimeMessage();
			boolean multipart = message.htmlBody() != null;
			MimeMessageHelper helper = new MimeMessageHelper(mime, multipart, StandardCharsets.UTF_8.name());
			helper.setFrom(from, fromName);
			helper.setTo(message.to());
			helper.setSubject(message.subject());
			if (multipart) {
				helper.setText(message.textBody(), message.htmlBody());
			} else {
				helper.setText(message.textBody());
			}
			javaMailSender.send(mime);
		} catch (MailException | MessagingException | UnsupportedEncodingException ex) {
			throw new EmailDeliveryException("SMTP delivery failed", ex);
		}
	}
}
