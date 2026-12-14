package com.bidpatch.server.user.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "auth_sessions", indexes = @Index(name = "ix_auth_sessions_expires", columnList = "expires_at"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthSession {
	@Id
	@Column(length = 36, columnDefinition = "CHAR(36)")
	@Getter
	private String id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	@Getter
	private User user;

	@Column(name = "expires_at", nullable = false)
	@Getter
	private Instant expiresAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	@Column(name = "refresh_generation")
	@Getter
	private Integer refreshGeneration;

	public AuthSession(User user, Instant expiresAt, boolean web) {
		this.id = UUID.randomUUID().toString();
		this.user = user;
		this.expiresAt = expiresAt;
		this.refreshGeneration = web ? 1 : null;
	}

	public boolean isActive(Instant now) {
		return revokedAt == null && now.isBefore(expiresAt);
	}

	public void revoke(Instant now) {
		if (revokedAt == null) {
			revokedAt = now;
		}
	}

	public void rotate() {
		refreshGeneration++;
	}
}
