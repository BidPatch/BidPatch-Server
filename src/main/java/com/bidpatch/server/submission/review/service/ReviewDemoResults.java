package com.bidpatch.server.submission.review.service;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.dto.ReviewDemoResponse;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewDemoResults {

	private final EntityManager entities;

	public ReviewDemoResults(EntityManager entities) {
		this.entities = entities;
	}

	@Transactional(readOnly = true)
	public ReviewDemoResponse read(Long reviewId) {
		Review review = entities.find(Review.class, reviewId);
		if (review == null) {
			throw new EntityNotFoundException("시연용 검토가 존재하지 않습니다.");
		}
		Checklist checklist = entities.find(Checklist.class, review.getChecklistId());
		if (checklist == null) {
			throw new EntityNotFoundException("시연용 체크리스트가 존재하지 않습니다.");
		}
		String versionId = checklist.getNoticeVersion().getId().toString();
		String checklistId = checklist.getId().toString();
		List<Document> pinned = entities.createQuery("""
				select p.document from ReviewDocument p where p.id.reviewId = :reviewId order by p.id.documentId
				""", Document.class).setParameter("reviewId", reviewId).getResultList();
		Set<Long> replaced = replacedPinnedIds(review.getTrackedNoticeId(), pinned);
		List<ReviewDemoResponse.Document> documents = pinned.stream().map(document -> toDocument(document, replaced)).toList();
		List<AnalysisAttempt> attempts = entities.createQuery("""
				select a from AnalysisAttempt a where a.reviewId = :reviewId order by a.attemptNumber desc
				""", AnalysisAttempt.class).setParameter("reviewId", reviewId).setMaxResults(1).getResultList();
		AnalysisAttempt last = attempts.isEmpty() ? null : attempts.getFirst();
		String retryAttemptId = last != null && review.getStatus() == Review.Status.FAILED
				&& last.getStatus() == AnalysisAttempt.Status.FAILED && last.getFailure() != null && last.getFailure().retryable()
				? last.getId().toString() : null;
		ReviewDemoResponse.Checklist check = checklist.getStatus() == Checklist.Status.READY
				? new ReviewDemoResponse.Checklist(checklistId, versionId, checklistItems(checklist.getId())) : null;
		ReviewDemoResponse.ReviewResult result = review.getStatus() == Review.Status.READY
				? new ReviewDemoResponse.ReviewResult(reviewId.toString(), versionId, checklistId,
						documents.stream().map(ReviewDemoResponse.Document::id).toList(), review.getCompletedAt(), reviewItems(reviewId))
				: null;
		return new ReviewDemoResponse(last != null, retryAttemptId,
				new ReviewDemoResponse.ChecklistResponse(versionId, checklist.getStatus().name(), check, toFailure(checklist.getFailure())),
				documents,
				new ReviewDemoResponse.ReviewResponse(versionId, review.getStatus().name(), result, List.of(), null,
						toFailure(review.getFailure())));
	}

	private List<ReviewDemoResponse.ChecklistItem> checklistItems(Long checklistId) {
		return entities.createQuery("""
				select i from ChecklistItem i where i.checklist.id = :checklistId order by i.position, i.id
				""", ChecklistItem.class).setParameter("checklistId", checklistId).getResultList().stream()
				.map(item -> new ReviewDemoResponse.ChecklistItem(item.getId().toString(),
						item.getPreviousItem() == null ? null : item.getPreviousItem().getId().toString(),
						item.getTitle(), item.getApplicability(), item.getRequiredDocuments(), item.getCriteria(), item.getDueAt(),
						item.getSubmissionMethod(), item.getEvidence().stream().map(ReviewDemoResults::toNoticeEvidence).toList()))
				.toList();
	}

	private List<ReviewDemoResponse.ReviewItem> reviewItems(Long reviewId) {
		return entities.createQuery("""
				select i from ReviewItem i where i.review.id = :reviewId order by i.checklistItemId
				""", ReviewItem.class).setParameter("reviewId", reviewId).getResultList().stream()
				.map(ReviewDemoResults::toReviewItem).toList();
	}

	private Set<Long> replacedPinnedIds(Long trackedNoticeId, List<Document> pinned) {
		if (pinned.isEmpty()) {
			return Set.of();
		}
		return Set.copyOf(entities.createQuery("""
				select d.replacesDocument.id from Document d
				where d.trackedNoticeId = :trackedNoticeId and d.replacesDocument.id in :pinnedIds
				""", Long.class).setParameter("trackedNoticeId", trackedNoticeId)
				.setParameter("pinnedIds", pinned.stream().map(Document::getId).toList()).getResultList());
	}

	private static ReviewDemoResponse.Document toDocument(Document document, Set<Long> replaced) {
		Document previous = document.getReplacesDocument();
		return new ReviewDemoResponse.Document(document.getId().toString(), document.getFileName(), document.getMediaType(),
				document.getSizeBytes(), document.getUploadedAt(), previous == null ? null : previous.getId().toString(),
				document.getDeletedAt() == null && !replaced.contains(document.getId()));
	}

	static ReviewDemoResponse.ReviewItem toReviewItem(ReviewItem item) {
		String status = item.getStatus() == ReviewItem.Status.NEEDS_CONFIRMATION ? "CHECK" : item.getStatus().name();
		return new ReviewDemoResponse.ReviewItem(item.getChecklistItemId().toString(), status, item.getReason(),
				item.getNextAction(), item.getNoticeEvidence().stream().map(ReviewDemoResults::toNoticeEvidence).toList(),
				item.getDocumentEvidence().stream().map(evidence -> new ReviewDemoResponse.DocumentEvidence(
						evidence.documentId().toString(), evidence.location(), evidence.excerpt())).toList());
	}

	private static ReviewDemoResponse.NoticeEvidence toNoticeEvidence(NoticeEvidence evidence) {
		return new ReviewDemoResponse.NoticeEvidence(evidence.noticeVersionId().toString(),
				Objects.toString(evidence.attachmentId(), null), evidence.location(), evidence.excerpt());
	}

	static ReviewDemoResponse.Failure toFailure(FailureDetails failure) {
		return failure == null ? null : new ReviewDemoResponse.Failure(failure.code(), failure.detail(), failure.retryable());
	}
}
