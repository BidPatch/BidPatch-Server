package com.bidpatch.server.notice.checklist.repository;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ChecklistRepository extends JpaRepository<Checklist, Long> {

	Optional<Checklist> findByNoticeVersion_Id(Long noticeVersionId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select checklist from Checklist checklist where checklist.id = :id")
	Optional<Checklist> findByIdForUpdate(@Param("id") Long id);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select checklist from Checklist checklist where checklist.noticeVersion.id = :noticeVersionId")
	Optional<Checklist> findByNoticeVersion_IdForUpdate(@Param("noticeVersionId") Long noticeVersionId);
}
