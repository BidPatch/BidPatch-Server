package com.bidpatch.server.submission.review.dto;

import com.bidpatch.server.submission.review.domain.DocumentEvidence;

public record ReviewDocumentEvidenceResponse(
		String documentId,
		String location,
		String excerpt
) {

	public static ReviewDocumentEvidenceResponse from(DocumentEvidence evidence) {
		return new ReviewDocumentEvidenceResponse(
				evidence.documentId().toString(),
				evidence.location(),
				evidence.excerpt()
		);
	}
}
