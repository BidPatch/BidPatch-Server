package com.bidpatch.server.tracking.imports.repository;

import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticeImportItemRepository extends JpaRepository<NoticeImportItem, Long> {
	List<NoticeImportItem> findByNoticeImport_IdOrderByPositionAsc(Long importId);
}
