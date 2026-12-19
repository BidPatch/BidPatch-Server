package com.bidpatch.server.notice.repository;

import com.bidpatch.server.notice.domain.Notice;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NoticeRepository extends JpaRepository<Notice, Long> {

	Optional<Notice> findByNoticeNumber(String noticeNumber);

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
}
