package com.bidpatch.server.submission.document.dto;

import com.bidpatch.server.submission.document.domain.Document;
import java.time.Instant;

public record DocumentResponse(
		String id,
		String fileName,
		String mediaType,
		long sizeBytes,
		Instant uploadedAt,
		String replacesDocumentId,
		boolean isCurrent
) {

	public static DocumentResponse from(Document document, boolean isCurrent) {
		Document replaces = document.getReplacesDocument();
		String replacesId = replaces == null ? null : replaces.getId().toString();
		return new DocumentResponse(
				document.getId().toString(),
				document.getFileName(),
				document.getMediaType(),
				document.getSizeBytes(),
				document.getUploadedAt(),
				replacesId,
				isCurrent
		);
	}
}
