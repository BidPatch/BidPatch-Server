package com.bidpatch.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.analysis.dto.ReviewAnalysisResponse;
import com.bidpatch.server.analysis.repository.ReviewAnalysisStore;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.submission.review.service.ReviewDemoResults;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.user.domain.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
class BidPatchServerApplicationTests {

	@PersistenceContext
	private EntityManager entityManager;
	@Autowired
	private ReviewAnalysisStore analysisStore;
	@Autowired
	private ReviewDemoResults reviewResults;

	@Test
	@Transactional
	void persistsVersionedReviewInputsAndAppliesAgentResultOnce() {
		Instant now = Instant.parse("2026-12-12T03:04:05.123456Z");
		User user = new User("사용자", "jpa-mapping-test@example.com", "test-hash");
		Notice notice = new Notice("R26BK-JPA-TEST", null, Notice.Status.ACTIVE, now,
				Notice.CollectionStatus.READY, null, null);
		entityManager.persist(user);
		entityManager.persist(notice);

		NoticeVersion version = new NoticeVersion(notice, 1, "001", null, "공고", null, null,
				now, null, null, "notice/body", "metadata-hash", "snapshot-hash", now);
		TrackedNotice tracking = new TrackedNotice(user.getId(), notice.getId(), now, null);
		entityManager.persist(version);
		entityManager.persist(tracking);

		NoticeEvidence evidence = new NoticeEvidence(version.getId(), null, "제출 안내", "가격입찰서 제출");
		SubmissionUnit unit = new SubmissionUnit(UnitCode.PRICE_BID, "가격입찰서", null, List.of(evidence));
		Checklist checklist = new Checklist(version, Checklist.Status.READY, null, List.of(unit), now, now);
		Document document = new Document(tracking.getId(), null, "proof.pdf", "application/pdf", 1024,
				"documents/proof.pdf", "upload-test-key", "request-fingerprint", now, null);
		entityManager.persist(checklist);
		ChecklistItem item = new ChecklistItem(checklist, null, 1, "가격입찰서", null,
				List.of("가격입찰서"), null, null, null, List.of(evidence));
		entityManager.persist(item);
		entityManager.persist(document);

		Review review = new Review(tracking.getId(), checklist.getId(), "document-set-hash",
				Review.Status.QUEUED, null, now, now, null);
		entityManager.persist(review);
		ReviewDocument input = new ReviewDocument(review, document.getId());
		SubmissionMarkId markId = new SubmissionMarkId(tracking.getId(), "001", UnitCode.PRICE_BID.name());
		entityManager.persist(input);
		entityManager.persist(new SubmissionMark(markId, now));
		entityManager.flush();
		entityManager.clear();

		assertThat(entityManager.find(NoticeVersion.class, version.getId()).getOfficialRevision()).isEqualTo("001");
		assertThat(entityManager.find(Checklist.class, checklist.getId()).getSubmissionUnits()).containsExactly(unit);
		assertThat(entityManager.find(ReviewDocument.class, input.getId()).getReview().getId()).isEqualTo(review.getId());
		assertThat(entityManager.find(SubmissionMark.class, markId).getMarkedAt()).isEqualTo(now);

		Long attemptId = analysisStore.enqueue(review.getId(), now, now.plusSeconds(900));
		assertThat(analysisStore.enqueue(review.getId(), now, now.plusSeconds(900))).isEqualTo(attemptId);
		var first = analysisStore.due(now).stream().filter(a -> a.id().equals(attemptId)).findFirst().orElseThrow();
		analysisStore.fail(first, new FailureDetails("ANALYSIS_EXPIRED", "검토 시간이 초과됐습니다.", true), now);
		assertThat(reviewResults.read(review.getId()).retryAttemptId()).isEqualTo(attemptId.toString());
		assertThat(analysisStore.enqueue(review.getId(), now, now.plusSeconds(900))).isEqualTo(attemptId);
		Long retryId = analysisStore.enqueue(review.getId(), attemptId, now, now.plusSeconds(900));
		assertThat(retryId).isNotEqualTo(attemptId);
		assertThat(analysisStore.enqueue(review.getId(), attemptId, now, now.plusSeconds(900))).isEqualTo(retryId);
		var queued = analysisStore.due(now).stream().filter(a -> a.id().equals(retryId)).findFirst().orElseThrow();
		assertThat(queued.idempotencyKey()).isNotEqualTo(first.idempotencyKey());
		assertThat(reviewResults.read(review.getId()).review().failure()).isNull();
		analysisStore.accepted(first, "old-agent-id", now, now.plusSeconds(2));
		assertThat(reviewResults.read(review.getId()).review().status()).isEqualTo("QUEUED");
		analysisStore.accepted(queued, "review-test-agent-id", now, now.plusSeconds(2));
		assertThat(reviewResults.read(review.getId()).review().status()).isEqualTo("RUNNING");
		Instant completed = now.plusSeconds(2);
		var polling = analysisStore.due(completed).stream().filter(a -> a.id().equals(retryId)).findFirst().orElseThrow();
		var result = new ReviewAnalysisResponse.Result(review.getId().toString(), List.of(new ReviewAnalysisResponse.Item(
				item.getId().toString(), ReviewAnalysisResponse.ItemStatus.NEEDS_UPDATE, "증빙 일부를 확인했습니다.",
				"나머지 증빙을 검토해 주세요.", List.of(new ReviewAnalysisResponse.NoticeEvidence(
						version.getId().toString(), null, evidence.location(), evidence.excerpt())),
				List.of(new ReviewAnalysisResponse.DocumentEvidence(document.getId().toString(), "1쪽", "가격입찰서")))));
		analysisStore.complete(polling, result, completed);
		analysisStore.complete(polling, result, completed);
		entityManager.flush();
		entityManager.clear();

		var response = reviewResults.read(review.getId());
		assertThat(response.started()).isTrue();
		assertThat(response.review().status()).isEqualTo("READY");
		assertThat(response.review().result().items()).hasSize(1);
		assertThat(response.review().result().items().getFirst().documentEvidence().getFirst().excerpt())
				.isEqualTo("가격입찰서");
	}
}
