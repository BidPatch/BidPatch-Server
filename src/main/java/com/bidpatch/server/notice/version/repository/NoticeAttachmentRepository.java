package com.bidpatch.server.notice.version.repository;

import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticeAttachmentRepository extends JpaRepository<NoticeAttachment, Long> {

	List<NoticeAttachment> findByNoticeVersion_IdOrderByIdAsc(Long noticeVersionId);

	Optional<NoticeAttachment> findByIdAndNoticeVersion_IdAndNoticeVersion_Notice_Id(
			Long attachmentId, Long noticeVersionId, Long noticeId);
}
