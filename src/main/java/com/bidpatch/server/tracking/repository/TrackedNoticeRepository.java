package com.bidpatch.server.tracking.repository;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TrackedNoticeRepository extends JpaRepository<TrackedNotice, Long> {

	List<TrackedNotice> findByUserIdAndUntrackedAtIsNullOrderByTrackedAtDescIdDesc(Long userId);

	Optional<TrackedNotice> findByIdAndUserIdAndUntrackedAtIsNull(Long id, Long userId);

	Optional<TrackedNotice> findByUserIdAndNoticeId(Long userId, Long noticeId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from TrackedNotice t where t.id = :id")
	Optional<TrackedNotice> findByIdForUpdate(@Param("id") Long id);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from TrackedNotice t where t.id = :id and t.userId = :userId")
	Optional<TrackedNotice> findByIdAndUserIdForUpdate(
			@Param("id") Long id,
			@Param("userId") Long userId
	);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from TrackedNotice t where t.id = :id and t.userId = :userId and t.untrackedAt is null")
	Optional<TrackedNotice> findByIdAndUserIdAndUntrackedAtIsNullForUpdate(
			@Param("id") Long id,
			@Param("userId") Long userId
	);

	@Query("""
			select new com.bidpatch.server.tracking.repository.OwnedTrackedNotice(t, n)
			from TrackedNotice t, Notice n
			where t.noticeId = n.id
			  and t.userId = :userId
			  and t.untrackedAt is null
			  and (:status is null or n.status = :status)
			  and (:cursor is null or t.id < :cursor)
			order by t.id desc
			""")
	List<OwnedTrackedNotice> findOwnedActive(
			@Param("userId") Long userId,
			@Param("status") Notice.Status status,
			@Param("cursor") Long cursor,
			Pageable pageable
	);

	@Query("""
			select new com.bidpatch.server.tracking.repository.OwnedTrackedNotice(t, n)
			from TrackedNotice t, Notice n
			where t.noticeId = n.id
			  and t.userId = :userId
			  and t.untrackedAt is null
			  and t.id = :trackedNoticeId
			""")
	Optional<OwnedTrackedNotice> findOwnedActiveById(
			@Param("userId") Long userId,
			@Param("trackedNoticeId") Long trackedNoticeId
	);

	@Query("select t.id from TrackedNotice t where t.noticeId = :noticeId and t.untrackedAt is null order by t.id asc")
	List<Long> findActiveIdsByNoticeId(@Param("noticeId") Long noticeId);

	List<TrackedNotice> findByNoticeIdAndUntrackedAtIsNullOrderByIdAsc(Long noticeId);

	@Query("""
			select distinct t.noticeId from TrackedNotice t, Notice n
			where n.id = t.noticeId and t.untrackedAt is null and n.status <> com.bidpatch.server.notice.domain.Notice.Status.ENDED
			order by t.noticeId asc
			""")
	List<Long> findActivelyTrackedOpenNoticeIds();
}
