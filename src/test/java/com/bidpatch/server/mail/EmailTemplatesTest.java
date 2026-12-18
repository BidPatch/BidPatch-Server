package com.bidpatch.server.mail;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class EmailTemplatesTest {

	@Test
	void verificationCodeContainsCodeAndValidity() {
		EmailMessage message = EmailTemplates.verificationCode("user@example.com", "000731", Duration.ofMinutes(10));

		assertThat(message.to()).isEqualTo("user@example.com");
		assertThat(message.textBody()).contains("인증코드: 000731").contains("10분");
		assertThat(message.htmlBody()).contains("000731").contains("10분");
		assertThat(message.htmlBody()).contains("cid:" + EmailLayout.LOGO_CID, "회원가입 인증", "<!doctype html>")
				.doesNotContain("{{");
	}

	@Test
	void layoutEscapesValuesAndDoesNotReplacePlaceholdersInsideContent() {
		String html = EmailLayout.render(EmailLayout.Tone.WARNING, "<b>", "제목 <x>", "미리보기", "<p>{{title}}</p>", "끝");

		assertThat(html).contains("&lt;b&gt;", "제목 &lt;x&gt;", "<p>{{title}}</p>", "#fff1e6");
	}

	@Test
	void masksRecipientInLogs() {
		assertThat(LoggingEmailSender.mask("user@example.com")).isEqualTo("u***@example.com");
		assertThat(LoggingEmailSender.mask("invalid")).isEqualTo("***");
	}
}
