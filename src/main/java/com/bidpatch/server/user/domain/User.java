package com.bidpatch.server.user.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "users", uniqueConstraints = {
		@UniqueConstraint(name = "uk_users_email", columnNames = {"email"})
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "name", nullable = false, length = 120)
	private String name;

	@Column(name = "email", nullable = false, length = 254)
	private String email;

	@Column(name = "password_hash", nullable = false, length = 255)
	private String passwordHash;

	@Column(name = "email_verified_at")
	private Instant emailVerifiedAt;

	@Column(name = "email_notifications_enabled", nullable = false,
			columnDefinition = "boolean not null default true")
	private boolean emailNotificationsEnabled = true;

	public User(String name, String email, String passwordHash) {
		this(name, email, passwordHash, null);
	}

	public User(String name, String email, String passwordHash, Instant emailVerifiedAt) {
		this.name = Objects.requireNonNull(name, "name");
		this.email = Objects.requireNonNull(email, "email");
		this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
		this.emailVerifiedAt = emailVerifiedAt;
		this.emailNotificationsEnabled = true;
	}

	public void updateEmailNotifications(boolean enabled) {
		this.emailNotificationsEnabled = enabled;
	}
}
