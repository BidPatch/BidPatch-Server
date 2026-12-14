package com.bidpatch.server.notice.repository;

import com.bidpatch.server.notice.domain.NoticePublicMetadata;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticePublicMetadataRepository extends JpaRepository<NoticePublicMetadata, Long> {
}
