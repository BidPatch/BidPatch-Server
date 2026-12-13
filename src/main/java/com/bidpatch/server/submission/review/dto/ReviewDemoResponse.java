package com.bidpatch.server.submission.review.dto;

import java.time.Instant;
import java.util.List;

/** Public review and checklist shapes bundled for the demo screen. */
public record ReviewDemoResponse(
		boolean started,
		String retryAttemptId,
		ChecklistResponse checklist,
		List<Document> documents,
		ReviewResponse review
) {
	public record ChecklistResponse(String noticeVersionId, String status, Checklist checklist, Failure failure) {
	}

	public record Checklist(String id, String noticeVersionId, List<ChecklistItem> items) {
	}

	public record ChecklistItem(
			String id,
			String previousItemId,
			String title,
			String applicability,
			List<String> requiredDocuments,
			String criteria,
			Instant dueAt,
			String submissionMethod,
			List<NoticeEvidence> evidence
	) {
	}

	public record Document(
			String id,
			String fileName,
			String mediaType,
			long sizeBytes,
			Instant uploadedAt,
			String replacesDocumentId,
			boolean isCurrent
	) {
	}

	public record ReviewResponse(
			String noticeVersionId,
			String status,
			ReviewResult result,
			List<ReviewRun> history,
			String nextCursor,
			Failure failure
	) {
	}

	public record ReviewResult(
			String id,
			String noticeVersionId,
			String checklistId,
			List<String> documentIds,
			Instant completedAt,
			List<ReviewItem> items
	) {
	}

	public record ReviewRun(String reviewId, String status, Instant createdAt) {
	}

	public record ReviewItem(
			String checklistItemId,
			String status,
			String reason,
			String nextAction,
			List<NoticeEvidence> noticeEvidence,
			List<DocumentEvidence> documentEvidence
	) {
	}

	public record NoticeEvidence(String noticeVersionId, String attachmentId, String location, String excerpt) {
	}

	public record DocumentEvidence(String documentId, String location, String excerpt) {
	}

	public record Failure(String code, String message, boolean retryable) {
	}
}
