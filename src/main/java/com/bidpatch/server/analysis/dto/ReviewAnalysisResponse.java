package com.bidpatch.server.analysis.dto;

import java.util.List;
import java.util.Objects;

/** Wire payloads returned by the Agent's DOCUMENT_REVIEW endpoints. */
public final class ReviewAnalysisResponse {

	private ReviewAnalysisResponse() {
	}

	public enum Status {
		QUEUED, RUNNING, SUCCEEDED, FAILED
	}

	public enum ItemStatus {
		SATISFIED, NEEDS_UPDATE, MISSING, NEEDS_CONFIRMATION
	}

	public record Accepted(String analysisId, Status status) {
		public Accepted {
			requireIdentifier(analysisId, "analysisId");
			if (status != Status.QUEUED) {
				throw new IllegalArgumentException("An accepted analysis must be queued");
			}
		}
	}

	public record StatusResponse(String analysisId, String type, Status status, Result result, Failure failure) {
		public StatusResponse {
			requireIdentifier(analysisId, "analysisId");
			if (!"DOCUMENT_REVIEW".equals(type)) {
				throw new IllegalArgumentException("An analysis must be a document review");
			}
			Objects.requireNonNull(status, "status");
			if ((status == Status.SUCCEEDED) != (result != null) || (status == Status.FAILED) != (failure != null)) {
				throw new IllegalArgumentException("The payload does not match the analysis status");
			}
		}
	}

	public record Result(String reviewId, List<Item> items) {
		public Result {
			requireIdentifier(reviewId, "reviewId");
			items = List.copyOf(items);
		}
	}

	public record Item(
			String checklistItemId,
			ItemStatus status,
			String reason,
			String nextAction,
			List<NoticeEvidence> noticeEvidence,
			List<DocumentEvidence> documentEvidence
	) {
		public Item {
			requireIdentifier(checklistItemId, "checklistItemId");
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(reason, "reason");
			noticeEvidence = List.copyOf(noticeEvidence);
			documentEvidence = List.copyOf(documentEvidence);
		}
	}

	public record NoticeEvidence(String noticeVersionId, String attachmentId, String location, String excerpt) {
		public NoticeEvidence {
			requireIdentifier(noticeVersionId, "noticeVersionId");
			if (attachmentId != null) {
				requireIdentifier(attachmentId, "attachmentId");
			}
			Objects.requireNonNull(location, "location");
			Objects.requireNonNull(excerpt, "excerpt");
		}
	}

	public record DocumentEvidence(String documentId, String location, String excerpt) {
		public DocumentEvidence {
			requireIdentifier(documentId, "documentId");
			Objects.requireNonNull(location, "location");
			Objects.requireNonNull(excerpt, "excerpt");
		}
	}

	public record Failure(String code, String detail, Boolean retryable) {
		public Failure {
			requireIdentifier(code, "code");
			Objects.requireNonNull(detail, "detail");
			Objects.requireNonNull(retryable, "retryable");
		}
	}

	private static void requireIdentifier(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + " is required");
		}
	}
}
