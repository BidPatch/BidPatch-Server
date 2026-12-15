package com.bidpatch.server.tracking.imports.dto;

import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import java.util.List;

public record NoticeImportResultResponse(
		String importId,
		String status,
		List<NoticeImportItemResponse> items,
		NoticeImportFailureResponse failure
) {
	public static NoticeImportResultResponse from(NoticeImport job, List<NoticeImportItemResponse> items) {
		return new NoticeImportResultResponse(
				job.getId().toString(),
				job.getStatus().name(),
				items,
				NoticeImportFailureResponse.from(job.getFailure())
		);
	}
}
