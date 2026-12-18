package com.bidpatch.server.mail;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MailConfigurationTest {

	private final MailConfiguration configuration = new MailConfiguration();

	@Test
	void usesLoggingSenderWhenDeliveryIsDisabled() {
		EmailSender sender = configuration.emailSender(false, "", "BidPatch", "", provider(null), new MockEnvironment());

		assertThat(sender).isInstanceOf(LoggingEmailSender.class);
	}

	@Test
	void rejectsDisabledDeliveryInProduction() {
		MockEnvironment production = new MockEnvironment();
		production.setActiveProfiles("prod");

		assertThatThrownBy(() -> configuration.emailSender(false, "", "BidPatch", "", provider(null), production))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("bidpatch.mail.enabled");
	}

	@Test
	void requiresSenderAddressWhenDeliveryIsEnabled() {
		assertThatThrownBy(() -> configuration.emailSender(true, " ", "BidPatch", "smtp.example.com",
				provider(new JavaMailSenderImpl()), new MockEnvironment()))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("BIDPATCH_MAIL_FROM");
	}

	@Test
	void requiresSmtpHostWhenDeliveryIsEnabled() {
		assertThatThrownBy(() -> configuration.emailSender(true, "noreply@example.com", "BidPatch", "",
				provider(new JavaMailSenderImpl()), new MockEnvironment()))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("BIDPATCH_MAIL_HOST");
	}

	@Test
	void usesSmtpSenderWhenDeliveryIsConfigured() {
		EmailSender sender = configuration.emailSender(true, "noreply@example.com", "BidPatch", "smtp.example.com",
				provider(new JavaMailSenderImpl()), new MockEnvironment());

		assertThat(sender).isInstanceOf(SmtpEmailSender.class);
	}

	private static ObjectProvider<JavaMailSender> provider(JavaMailSender sender) {
		DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
		if (sender != null) {
			factory.registerSingleton("javaMailSender", sender);
		}
		return factory.getBeanProvider(JavaMailSender.class);
	}
}
