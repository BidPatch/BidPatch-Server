package com.bidpatch.server.user.security;

import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.repository.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

@Configuration
public class AccountAuthenticationConfiguration {

	@Bean
	UserDetailsService accountDetailsService(UserRepository userRepository) {
		return email -> userRepository.findByEmail(email)
				.map(user -> new AccountPrincipal(UserSummary.from(user), user.getPasswordHash()))
				.orElseThrow(() -> new UsernameNotFoundException("Account not found"));
	}

	@Bean
	AuthenticationManager accountAuthenticationManager(UserDetailsService accountDetailsService,
			PasswordEncoder passwordEncoder) {
		DaoAuthenticationProvider provider = new DaoAuthenticationProvider(accountDetailsService);
		provider.setPasswordEncoder(passwordEncoder);
		return new ProviderManager(provider);
	}

	public static final class AccountPrincipal extends User {
		private final UserSummary user;

		AccountPrincipal(UserSummary user, String passwordHash) {
			super(user.email(), passwordHash, List.of());
			this.user = user;
		}

		public UserSummary user() {
			return user;
		}
	}
}
