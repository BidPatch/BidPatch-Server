package com.bidpatch.server.analysis.repository;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.review.domain.DocumentEvidence;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ReviewAnalysisStore {

	private final EntityManager entities;

	public ReviewAnalysisStore(EntityManager entities) {
		this.entities = entities;
	}

	@Transactional
	public Long enqueue(Long reviewId, Instant now, Instant expiresAt) {
		return enqueue(reviewId, null, now, expiresAt);
	}

	@Transactional
	public Long enqueue(Long reviewId, Long retryAttemptId, Instant now, Instant expiresAt) {
		Review review = entities.find(Review.class, reviewId, LockModeType.PESSIMISTIC_WRITE);
		if (review == null) {
			throw new IllegalArgumentException("검토가 존재하지 않습니다.");
		}
		List<AnalysisAttempt> existing = entities.createQuery("""
				select a from AnalysisAttempt a where a.reviewId = :reviewId order by a.attemptNumber desc
				""", AnalysisAttempt.class).setParameter("reviewId", reviewId).setMaxResults(1).getResultList();
		AnalysisAttempt last = existing.isEmpty() ? null : existing.getFirst();
		boolean retry = last != null && last.getId().equals(retryAttemptId) && review.getStatus() == Review.Status.FAILED
				&& last.getStatus() == AnalysisAttempt.Status.FAILED && last.getFailure() != null && last.getFailure().retryable();
		if (last != null && !retry) {
			return last.getId();
		}
		Checklist checklist = entities.find(Checklist.class, review.getChecklistId());
		if ((!retry && review.getStatus() != Review.Status.QUEUED) || !now.isBefore(expiresAt)
				|| checklist == null || checklist.getStatus() != Checklist.Status.READY || pinnedDocuments(reviewId).isEmpty()) {
			throw new IllegalArgumentException("검토를 시작하려면 준비된 체크리스트와 지정 서류가 필요합니다.");
		}
		int attemptNumber = last == null ? 1 : last.getAttemptNumber() + 1;
		if (retry) {
			review.requeue(now);
		}
		AnalysisAttempt attempt = new AnalysisAttempt(null, null, reviewId, attemptNumber,
				"analysis:document_review:" + reviewId + ":" + attemptNumber, null, AnalysisAttempt.Status.QUEUED,
				now, expiresAt, null, now);
		entities.persist(attempt);
		return attempt.getId();
	}

	@Transactional(readOnly = true)
	public List<Attempt> due(Instant now) {
		return entities.createQuery("""
				select a from AnalysisAttempt a
				where a.reviewId is not null and a.status in :statuses and a.nextRunAt <= :now
				order by a.nextRunAt, a.id
				""", AnalysisAttempt.class)
				.setParameter("statuses", List.of(AnalysisAttempt.Status.QUEUED, AnalysisAttempt.Status.POLLING))
				.setParameter("now", now).setMaxResults(16).getResultList().stream().map(Attempt::new).toList();
	}

	@Transactional
	public void accepted(Attempt expected, String analysisId, Instant now, Instant nextRunAt) {
		Active active = lockActive(expected);
		if (active != null) {
			active.attempt().accepted(analysisId, nextRunAt);
			active.review().running(now);
		}
	}

	@Transactional
	public void reschedule(Attempt expected, Instant nextRunAt) {
		Active active = lockActive(expected);
		if (active != null) {
			active.attempt().reschedule(nextRunAt);
		}
	}

	@Transactional
	public void fail(Attempt expected, FailureDetails failure, Instant now) {
		Active active = lockActive(expected);
		if (active != null) {
			fail(active, failure, now);
		}
	}

	@Transactional
	public void complete(Attempt expected, ReviewAnalysisResponse.Result result, Instant now) {
		Active active = lockActive(expected);
		if (active == null) {
			return;
		}
		List<ReviewItem> items;
		try {
			items = validatedItems(active.review(), result);
		} catch (IllegalArgumentException ex) {
			fail(active, new FailureDetails("INVALID_AGENT_RESPONSE", ex.getMessage(), false), now);
			return;
		}
		items.forEach(entities::persist);
		active.attempt().succeed();
		active.review().ready(now);
	}

	private static void fail(Active active, FailureDetails failure, Instant now) {
		active.attempt().fail(failure);
		active.review().failed(failure, now);
	}

	private Active lockActive(Attempt expected) {
		Review review = entities.find(Review.class, expected.reviewId(), LockModeType.PESSIMISTIC_WRITE);
		AnalysisAttempt attempt = entities.find(AnalysisAttempt.class, expected.id(), LockModeType.PESSIMISTIC_WRITE);
		if (review == null || attempt == null || review.getStatus() == Review.Status.READY
				|| review.getStatus() == Review.Status.FAILED || !Objects.equals(attempt.getReviewId(), expected.reviewId())
				|| attempt.getStatus() != expected.status() || !Objects.equals(attempt.getAnalysisId(), expected.analysisId())) {
			return null;
		}
		return new Active(review, attempt);
	}

	private List<Long> pinnedDocuments(Long reviewId) {
		return entities.createQuery("select d.id.documentId from ReviewDocument d where d.id.reviewId = :id", Long.class)
				.setParameter("id", reviewId).getResultList();
	}

	private List<ReviewItem> validatedItems(Review review, ReviewAnalysisResponse.Result result) {
		if (!review.getId().toString().equals(result.reviewId())) {
			throw new IllegalArgumentException("검토 결과의 ID가 저장된 검토와 일치하지 않습니다.");
		}
		var requirements = entities.createQuery("""
				select i from ChecklistItem i where i.checklist.id = :checklistId
				""", ChecklistItem.class).setParameter("checklistId", review.getChecklistId()).getResultList().stream()
				.collect(Collectors.toMap(item -> item.getId().toString(), Function.identity()));
		var documents = pinnedDocuments(review.getId()).stream().collect(Collectors.toMap(Object::toString, Function.identity()));
		Set<String> seen = new HashSet<>();
		List<ReviewItem> items = new ArrayList<>();
		for (ReviewAnalysisResponse.Item item : result.items()) {
			ChecklistItem requirement = requirements.get(item.checklistItemId());
			if (requirement == null || !seen.add(item.checklistItemId())) {
				throw new IllegalArgumentException("검토 결과에 잘못되었거나 중복된 체크리스트 항목이 있습니다.");
			}
			List<NoticeEvidence> noticeEvidence = item.noticeEvidence().stream().map(ref -> new NoticeEvidence(
					Long.valueOf(ref.noticeVersionId()), ref.attachmentId() == null ? null : Long.valueOf(ref.attachmentId()),
					ref.location(), ref.excerpt())).toList();
			if (!requirement.getEvidence().containsAll(noticeEvidence)) {
				throw new IllegalArgumentException("검토 결과의 공고 근거가 체크리스트와 일치하지 않습니다.");
			}
			List<DocumentEvidence> documentEvidence = item.documentEvidence().stream().map(ref -> {
				Long documentId = documents.get(ref.documentId());
				if (documentId == null) {
					throw new IllegalArgumentException("검토 결과에 지정하지 않은 문서 근거가 있습니다.");
				}
				return new DocumentEvidence(documentId, ref.location(), ref.excerpt());
			}).toList();
			items.add(new ReviewItem(review, requirement.getId(), ReviewItem.Status.valueOf(item.status().name()),
					item.reason(), item.nextAction(), requirement.getEvidence(), documentEvidence));
		}
		if (seen.size() != requirements.size()) {
			throw new IllegalArgumentException("검토 결과에 누락된 체크리스트 항목이 있습니다.");
		}
		return items;
	}

	public record Attempt(Long id, Long reviewId, String idempotencyKey, String analysisId, AnalysisAttempt.Status status,
			Instant expiresAt) {
		Attempt(AnalysisAttempt attempt) {
			this(attempt.getId(), attempt.getReviewId(), attempt.getIdempotencyKey(), attempt.getAnalysisId(),
					attempt.getStatus(), attempt.getExpiresAt());
		}
	}

	private record Active(Review review, AnalysisAttempt attempt) {
	}
}
