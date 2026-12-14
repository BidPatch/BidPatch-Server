package com.bidpatch.server.user.repository;

import com.bidpatch.server.user.domain.AuthSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface AuthSessionRepository extends JpaRepository<AuthSession, String> {
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select s from AuthSession s where s.id = :id")
	Optional<AuthSession> lockById(@Param("id") String id);

	boolean existsByIdAndUser_IdAndRevokedAtIsNullAndExpiresAtAfter(String id, Long userId, Instant now);

	@Modifying
	@Query("delete from AuthSession s where s.expiresAt <= :now")
	int deleteExpired(@Param("now") Instant now);
}
