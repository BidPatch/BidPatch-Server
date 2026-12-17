package com.bidpatch.server.submission.review.repository;

import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.submission.review.domain.ReviewDocumentId;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReviewDocumentRepository extends JpaRepository<ReviewDocument, ReviewDocumentId> {

	@Query("select rd.id.documentId from ReviewDocument rd where rd.id.reviewId = :reviewId order by rd.id.documentId asc")
	List<Long> findDocumentIdsByReviewIdOrderByDocumentIdAsc(@Param("reviewId") Long reviewId);
}
