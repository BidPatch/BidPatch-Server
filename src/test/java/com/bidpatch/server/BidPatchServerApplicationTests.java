package com.bidpatch.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.user.domain.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
class BidPatchServerApplicationTests {

	@PersistenceContext
	private EntityManager entityManager;

	@Test
	@Transactional
	void persistsVersionedReviewInputsAndSubmissionMark() {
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
		entityManager.persist(document);

		Review review = new Review(tracking.getId(), checklist.getId(), "document-set-hash",
				Review.Status.QUEUED, null, now, now, null);
		entityManager.persist(review);
		ReviewDocument input = new ReviewDocument(review, document.getId());
		SubmissionMarkId markId = new SubmissionMarkId(tracking.getId(), "001", UnitCode.PRICE_BID.name());
		entityManager.persist(input);
		entityManager.persist(new SubmissionMark(markId, now));
		entityManager.persist(new AnalysisAttempt(null, null, review.getId(), 1, "review-test-key",
				null, AnalysisAttempt.Status.QUEUED, now, now.plusSeconds(900), null, now));

		entityManager.flush();
		entityManager.clear();

		assertThat(entityManager.find(NoticeVersion.class, version.getId()).getOfficialRevision()).isEqualTo("001");
		assertThat(entityManager.find(Checklist.class, checklist.getId()).getSubmissionUnits()).containsExactly(unit);
		assertThat(entityManager.find(ReviewDocument.class, input.getId()).getReview().getId()).isEqualTo(review.getId());
		assertThat(entityManager.find(SubmissionMark.class, markId).getMarkedAt()).isEqualTo(now);
	}
}
