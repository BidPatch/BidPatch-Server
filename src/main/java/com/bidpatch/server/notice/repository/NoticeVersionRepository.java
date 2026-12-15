package com.bidpatch.server.notice.repository;

import com.bidpatch.server.notice.version.domain.NoticeVersion;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticeVersionRepository extends JpaRepository<NoticeVersion, Long> {

	Optional<NoticeVersion> findFirstByNotice_IdOrderByVersionNumberDesc(Long noticeId);
}
