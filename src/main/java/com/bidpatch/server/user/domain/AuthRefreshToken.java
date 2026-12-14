package com.bidpatch.server.user.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

@Entity
@Table(name = "auth_refresh_tokens", uniqueConstraints = @UniqueConstraint(
		name = "uk_auth_refresh_session_generation", columnNames = {"session_id", "generation"}))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthRefreshToken {
	@Id
	@Column(name = "token_hash", length = 32, columnDefinition = "BINARY(32)")
	private byte[] tokenHash;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "session_id", nullable = false)
	@OnDelete(action = OnDeleteAction.CASCADE)
	private AuthSession session;

	@Column(nullable = false)
	private int generation;

	public AuthRefreshToken(byte[] tokenHash, AuthSession session) {
		this.tokenHash = tokenHash.clone();
		this.session = session;
		this.generation = session.getRefreshGeneration();
	}
}
