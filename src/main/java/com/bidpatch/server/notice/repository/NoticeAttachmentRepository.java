package com.bidpatch.server.notice.repository;

import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticeAttachmentRepository extends JpaRepository<NoticeAttachment, Long> {
}
