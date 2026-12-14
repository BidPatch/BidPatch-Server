package com.bidpatch.server.user.repository;

import com.bidpatch.server.user.domain.AuthRefreshToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface AuthRefreshTokenRepository extends JpaRepository<AuthRefreshToken, byte[]> {
	interface TokenReference {
		String getSessionId();
		int getGeneration();
	}

	@Query("select t.session.id as sessionId, t.generation as generation from AuthRefreshToken t where t.tokenHash = :hash")
	Optional<TokenReference> findReference(@Param("hash") byte[] hash);
}
