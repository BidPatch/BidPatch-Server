package com.bidpatch.server.mail;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.mail.javamail.JavaMailSender;

@Configuration
class MailConfiguration {

	@Bean
	EmailSender emailSender(@Value("${bidpatch.mail.enabled:false}") boolean enabled,
			@Value("${bidpatch.mail.from:}") String from,
			@Value("${bidpatch.mail.from-name:BidPatch}") String fromName,
			@Value("${spring.mail.host:}") String host,
			ObjectProvider<JavaMailSender> javaMailSender, Environment environment) {
		boolean production = environment.acceptsProfiles(Profiles.of("prod"));
		if (!enabled) {
			if (production) {
				throw new IllegalStateException("Set bidpatch.mail.enabled=true for the production environment");
			}
			return new LoggingEmailSender();
		}
		if (from.isBlank()) {
			throw new IllegalStateException("Set BIDPATCH_MAIL_FROM when mail delivery is enabled");
		}
		JavaMailSender sender = javaMailSender.getIfAvailable();
		if (host.isBlank() || sender == null) {
			throw new IllegalStateException("Set BIDPATCH_MAIL_HOST when mail delivery is enabled");
		}
		return new SmtpEmailSender(sender, from, fromName);
	}
}
