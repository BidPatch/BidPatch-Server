package com.bidpatch.server.submission.review.repository;

import com.bidpatch.server.submission.review.domain.Review;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReviewRepository extends JpaRepository<Review, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select review from Review review where review.id = :id")
	Optional<Review> findByIdForUpdate(@Param("id") Long id);

	Optional<Review> findByIdAndTrackedNoticeId(Long id, Long trackedNoticeId);

	Optional<Review> findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(
			Long trackedNoticeId,
			Long checklistId,
			String documentSetHash
	);

	Optional<Review> findFirstByTrackedNoticeIdAndChecklistIdOrderByIdDesc(
			Long trackedNoticeId,
			Long checklistId
	);

	List<Review> findByTrackedNoticeIdAndChecklistIdOrderByIdDesc(
			Long trackedNoticeId,
			Long checklistId,
			Pageable pageable
	);

	List<Review> findByTrackedNoticeIdAndChecklistIdAndIdLessThanOrderByIdDesc(
			Long trackedNoticeId,
			Long checklistId,
			Long cursor,
			Pageable pageable
	);
}
