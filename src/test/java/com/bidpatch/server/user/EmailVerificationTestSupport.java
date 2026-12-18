package com.bidpatch.server.user;

import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * 통합 테스트에서 {@code @MockitoBean EmailSender}가 받은 인증 메일의 6자리 코드를 꺼낸다.
 */
public final class EmailVerificationTestSupport {

	private EmailVerificationTestSupport() {
	}

	public static String lastCodeSentTo(EmailSender emailSender, String email) {
		ArgumentCaptor<EmailMessage> captor = ArgumentCaptor.forClass(EmailMessage.class);
		verify(emailSender, atLeastOnce()).send(captor.capture());
		List<EmailMessage> sent = captor.getAllValues().stream().filter(message -> message.to().equals(email)).toList();
		if (sent.isEmpty()) {
			throw new AssertionError("No verification mail was sent to the address");
		}
		String subject = sent.getLast().subject();
		return subject.substring(subject.length() - 6);
	}
}
