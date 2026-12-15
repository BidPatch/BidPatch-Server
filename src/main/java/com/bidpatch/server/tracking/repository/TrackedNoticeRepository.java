package com.bidpatch.server.tracking.repository;

import com.bidpatch.server.tracking.domain.TrackedNotice;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TrackedNoticeRepository extends JpaRepository<TrackedNotice, Long> {
	List<TrackedNotice> findByUserIdAndUntrackedAtIsNullOrderByTrackedAtDescIdDesc(Long userId);
	Optional<TrackedNotice> findByIdAndUserIdAndUntrackedAtIsNull(Long id, Long userId);
	Optional<TrackedNotice> findByUserIdAndNoticeId(Long userId, Long noticeId);
}
