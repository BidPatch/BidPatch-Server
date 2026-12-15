package com.bidpatch.server.tracking.dto;

import com.bidpatch.server.notice.version.domain.NoticeAttachment;

public record NoticeAttachmentResponse(String id, String fileName, String sourceUrl) {

	public static NoticeAttachmentResponse from(NoticeAttachment attachment) {
		return new NoticeAttachmentResponse(
				attachment.getId().toString(),
				attachment.getFileName(),
				attachment.getSourceUrl()
		);
	}
}
