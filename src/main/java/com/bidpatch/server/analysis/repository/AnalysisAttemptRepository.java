package com.bidpatch.server.analysis.repository;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnalysisAttemptRepository extends JpaRepository<AnalysisAttempt, Long> {

	@Query("select attempt.id from AnalysisAttempt attempt"
			+ " where (attempt.checklistId is not null or attempt.reviewId is not null)"
			+ " and attempt.status in :statuses"
			+ " and attempt.nextRunAt is not null"
			+ " and attempt.nextRunAt <= :now"
			+ " order by attempt.nextRunAt asc, attempt.id asc")
	List<Long> findDueAttemptIds(
			@Param("statuses") List<AnalysisAttempt.Status> statuses,
			@Param("now") Instant now,
			Pageable pageable
	);

	@Query("select attempt.id from AnalysisAttempt attempt"
			+ " where attempt.checklistId is not null"
			+ " and attempt.status in :statuses"
			+ " and attempt.nextRunAt is not null"
			+ " and attempt.nextRunAt <= :now"
			+ " order by attempt.nextRunAt asc, attempt.id asc")
	List<Long> findDueChecklistIds(
			@Param("statuses") List<AnalysisAttempt.Status> statuses,
			@Param("now") Instant now,
			Pageable pageable
	);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select attempt from AnalysisAttempt attempt where attempt.id = :id")
	Optional<AnalysisAttempt> findByIdForUpdate(@Param("id") Long id);

	Optional<AnalysisAttempt> findFirstByChecklistIdOrderByAttemptNumberDesc(Long checklistId);

	Optional<AnalysisAttempt> findFirstByReviewIdOrderByAttemptNumberDesc(Long reviewId);
}
