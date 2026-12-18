package com.bidpatch.server.notice.repository;

import com.bidpatch.server.notice.domain.Notice;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NoticeRepository extends JpaRepository<Notice, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select n from Notice n where n.noticeNumber = :number")
	Optional<Notice> findByNumberForUpdate(@Param("number") String number);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select n from Notice n where n.id = :id")
	Optional<Notice> findByIdForUpdate(@Param("id") Long id);

	@Query("""
			select distinct n.id from Notice n
			where n.status in :statuses
			  and exists (select 1 from TrackedNotice t where t.noticeId = n.id and t.untrackedAt is null)
			order by n.id asc
			""")
	List<Long> findMonitorableIds(@Param("statuses") Collection<Notice.Status> statuses);

	@Query("""
			select distinct n.id from Notice n
			where n.status in :statuses
			  and exists (select 1 from TrackedNotice t where t.noticeId = n.id and t.untrackedAt is null)
			  and exists (
				select 1 from NoticeVersion nv
				where nv.notice.id = n.id
				  and nv.versionNumber = (
					select max(nv2.versionNumber) from NoticeVersion nv2 where nv2.notice.id = n.id
				  )
				  and nv.bidDeadlineAt is not null
				  and nv.bidDeadlineAt > :fromDeadline
				  and nv.bidDeadlineAt <= :toDeadline
			  )
			order by n.id asc
			""")
	List<Long> findUrgentMonitorableIds(
			@Param("statuses") Collection<Notice.Status> statuses,
			@Param("fromDeadline") Instant fromDeadline,
			@Param("toDeadline") Instant toDeadline
	);
}
