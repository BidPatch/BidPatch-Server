package com.bidpatch.server.submission.review.repository;

import com.bidpatch.server.submission.review.domain.ReviewItem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReviewItemRepository extends JpaRepository<ReviewItem, Long> {

	boolean existsByReview_Id(Long reviewId);

	@Query("""
			select ri
			from ReviewItem ri
			join ChecklistItem ci on ci.id = ri.checklistItemId
			where ri.review.id = :reviewId
			order by ci.position asc, ri.id asc
			""")
	List<ReviewItem> findByReviewIdOrderByChecklistPositionAsc(@Param("reviewId") Long reviewId);
}
