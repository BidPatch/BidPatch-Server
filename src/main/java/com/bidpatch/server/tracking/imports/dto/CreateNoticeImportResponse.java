package com.bidpatch.server.tracking.imports.dto;

import com.bidpatch.server.tracking.imports.domain.NoticeImport;

public record CreateNoticeImportResponse(String importId, String status) {

	public static CreateNoticeImportResponse from(Long importId, NoticeImport.Status status) {
		return new CreateNoticeImportResponse(importId.toString(), status.name());
	}
}
