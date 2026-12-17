package com.bidpatch.server.submission.document.repository;

import com.bidpatch.server.submission.document.domain.Document;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentRepository extends JpaRepository<Document, Long> {

	@EntityGraph(attributePaths = "replacesDocument")
	Optional<Document> findByTrackedNoticeIdAndIdempotencyKey(Long trackedNoticeId, String idempotencyKey);

	@EntityGraph(attributePaths = "replacesDocument")
	Optional<Document> findByIdAndTrackedNoticeId(Long id, Long trackedNoticeId);

	boolean existsByReplacesDocument_Id(Long replacesDocumentId);

	@EntityGraph(attributePaths = "replacesDocument")
	List<Document> findByTrackedNoticeIdAndDeletedAtIsNullOrderByIdDesc(Long trackedNoticeId, Pageable pageable);

	@EntityGraph(attributePaths = "replacesDocument")
	List<Document> findByTrackedNoticeIdAndDeletedAtIsNullAndIdLessThanOrderByIdDesc(
			Long trackedNoticeId,
			Long cursor,
			Pageable pageable
	);

	@Query("select d.replacesDocument.id from Document d where d.replacesDocument.id in :documentIds")
	Set<Long> findSupersededDocumentIds(@Param("documentIds") Collection<Long> documentIds);

	@Query("""
			select coalesce(sum(d.sizeBytes), 0)
			from Document d
			where d.trackedNoticeId = :trackedNoticeId
			  and d.deletedAt is null
			  and not exists (
			      select 1 from Document child where child.replacesDocument = d
			  )
			""")
	long sumCurrentSizeBytes(@Param("trackedNoticeId") Long trackedNoticeId);

	@Query("""
			select d
			from Document d
			where d.trackedNoticeId = :trackedNoticeId
			  and d.deletedAt is null
			  and not exists (
			      select 1 from Document child where child.replacesDocument = d
			  )
			order by d.id asc
			""")
	List<Document> findCurrentDocumentsOrderByIdAsc(@Param("trackedNoticeId") Long trackedNoticeId);
}
