package com.bidpatch.server.mail;

import com.bidpatch.server.mail.exception.EmailDeliveryException;
import jakarta.mail.Address;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Duration;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmtpEmailSenderTest {

	private final JavaMailSender javaMailSender = mock(JavaMailSender.class);
	private final SmtpEmailSender sender = new SmtpEmailSender(javaMailSender, "noreply@example.com", "BidPatch");

	SmtpEmailSenderTest() {
		when(javaMailSender.createMimeMessage()).thenAnswer(ignored -> new MimeMessage(Session.getInstance(new Properties())));
	}

	@Test
	void sendsUtf8MessageWithSenderNameAndBothBodies() throws Exception {
		sender.send(EmailTemplates.verificationCode("user@example.com", "042917", Duration.ofMinutes(10)));

		ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
		verify(javaMailSender).send(captor.capture());
		MimeMessage sent = captor.getValue();
		sent.saveChanges();
		Address[] from = sent.getFrom();
		assertThat(((InternetAddress) from[0]).getAddress()).isEqualTo("noreply@example.com");
		assertThat(((InternetAddress) from[0]).getPersonal()).isEqualTo("BidPatch");
		assertThat(sent.getAllRecipients()).extracting(Address::toString).containsExactly("user@example.com");
		assertThat(sent.getSubject()).isEqualTo("[BidPatch] 이메일 인증코드 042917");
		assertThat(sent.getContentType()).startsWith("multipart/");
		java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
		sent.writeTo(raw);
		String mime = raw.toString(java.nio.charset.StandardCharsets.US_ASCII);
		assertThat(mime).contains("multipart/related", "Content-ID: <bidpatch-mark>", "image/png");
	}

	@Test
	void doesNotAttachLogoWhenHtmlDoesNotReferenceIt() throws Exception {
		sender.send(new EmailMessage("user@example.com", "subject", "body", "<p>plain</p>"));

		ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
		verify(javaMailSender).send(captor.capture());
		MimeMessage sent = captor.getValue();
		sent.saveChanges();
		java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
		sent.writeTo(raw);
		assertThat(raw.toString(java.nio.charset.StandardCharsets.US_ASCII)).doesNotContain("Content-ID");
	}

	@Test
	void wrapsDeliveryFailure() {
		doThrow(new MailSendException("connection refused")).when(javaMailSender).send(any(MimeMessage.class));

		assertThatThrownBy(() -> sender.send(new EmailMessage("user@example.com", "subject", "body", null)))
				.isInstanceOf(EmailDeliveryException.class).hasCauseInstanceOf(MailSendException.class);
	}
}
