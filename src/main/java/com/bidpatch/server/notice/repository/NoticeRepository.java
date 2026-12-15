package com.bidpatch.server.notice.repository;

import com.bidpatch.server.notice.domain.Notice;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NoticeRepository extends JpaRepository<Notice, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select n from Notice n where n.noticeNumber = :number")
	Optional<Notice> findByNumberForUpdate(@Param("number") String number);
}
