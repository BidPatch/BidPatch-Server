package com.bidpatch.server.notice.version.repository;

import com.bidpatch.server.notice.version.domain.NoticeVersion;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticeVersionRepository extends JpaRepository<NoticeVersion, Long> {

	Optional<NoticeVersion> findFirstByNotice_IdOrderByVersionNumberDesc(Long noticeId);

	Optional<NoticeVersion> findByIdAndNotice_Id(Long id, Long noticeId);

	List<NoticeVersion> findByNotice_IdOrderByVersionNumberDesc(Long noticeId, Pageable pageable);

	List<NoticeVersion> findByNotice_IdAndVersionNumberLessThanOrderByVersionNumberDesc(
			Long noticeId, int versionNumber, Pageable pageable);
}
