package com.bidpatch.server.user.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "auth_sessions", indexes = @Index(name = "ix_auth_sessions_expires", columnList = "expires_at"))
public class AuthSession {
	@Id
	@Column(length = 36, columnDefinition = "CHAR(36)")
	private String id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private User user;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	@Column(name = "refresh_generation")
	private Integer refreshGeneration;

	protected AuthSession() {}

	public AuthSession(User user, Instant expiresAt, boolean web) {
		this.id = UUID.randomUUID().toString();
		this.user = user;
		this.expiresAt = expiresAt;
		this.refreshGeneration = web ? 1 : null;
	}

	public String getId() { return id; }
	public User getUser() { return user; }
	public Instant getExpiresAt() { return expiresAt; }
	public Integer getRefreshGeneration() { return refreshGeneration; }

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
