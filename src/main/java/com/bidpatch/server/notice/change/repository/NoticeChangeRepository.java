package com.bidpatch.server.notice.change.repository;

import com.bidpatch.server.notice.change.domain.NoticeChange;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NoticeChangeRepository extends JpaRepository<NoticeChange, Long> {

	Optional<NoticeChange> findByToVersion_Id(Long toVersionId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select nc from NoticeChange nc join fetch nc.fromVersion join fetch nc.toVersion where nc.id = :id")
	Optional<NoticeChange> findByIdForUpdate(@Param("id") Long id);

	@Query("""
			select nc from NoticeChange nc
			join fetch nc.fromVersion
			join fetch nc.toVersion tv
			where tv.notice.id = :noticeId
			  and (:cursor is null or nc.id < :cursor)
			order by nc.id desc
			""")
	List<NoticeChange> findPageByNoticeId(
			@Param("noticeId") Long noticeId,
			@Param("cursor") Long cursor,
			Pageable pageable
	);

	@Query("""
			select nc from NoticeChange nc
			join fetch nc.fromVersion
			join fetch nc.toVersion tv
			where tv.notice.id = :noticeId
			  and tv.id = :toVersionId
			""")
	Optional<NoticeChange> findByNoticeIdAndToVersionId(
			@Param("noticeId") Long noticeId,
			@Param("toVersionId") Long toVersionId
	);
}
