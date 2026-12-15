package com.bidpatch.server.tracking.imports.repository;

import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NoticeImportRepository extends JpaRepository<NoticeImport, Long> {
	Optional<NoticeImport> findByUserIdAndIdempotencyKey(Long userId, String key);
	Optional<NoticeImport> findByIdAndUserId(Long id, Long userId);

	@Query("select job.id from NoticeImport job where job.status = :queued"
			+ " or (job.status = :running and job.updatedAt < :staleBefore) order by job.id")
	List<Long> findClaimableIds(@Param("queued") NoticeImport.Status queued,
			@Param("running") NoticeImport.Status running, @Param("staleBefore") Instant staleBefore, Pageable page);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select job from NoticeImport job where job.id = :id")
	Optional<NoticeImport> findByIdForUpdate(@Param("id") Long id);
}
