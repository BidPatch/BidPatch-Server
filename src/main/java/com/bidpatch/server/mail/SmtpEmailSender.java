package com.bidpatch.server.mail;

import com.bidpatch.server.mail.exception.EmailDeliveryException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;

class SmtpEmailSender implements EmailSender {

	private static final ClassPathResource LOGO = new ClassPathResource(EmailLayout.LOGO_PATH);

	private final JavaMailSender javaMailSender;
	private final String from;
	private final String fromName;

	SmtpEmailSender(JavaMailSender javaMailSender, String from, String fromName) {
		this.javaMailSender = javaMailSender;
		this.from = from;
		this.fromName = fromName;
	}

	@Override
	public boolean isLive() {
		return true;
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
				if (message.htmlBody().contains("cid:" + EmailLayout.LOGO_CID)) {
					helper.addInline(EmailLayout.LOGO_CID, LOGO, "image/png");
				}
			} else {
				helper.setText(message.textBody());
			}
			javaMailSender.send(mime);
		} catch (MailException | MessagingException | UnsupportedEncodingException ex) {
			throw new EmailDeliveryException("SMTP delivery failed", ex);
		}
	}
}
