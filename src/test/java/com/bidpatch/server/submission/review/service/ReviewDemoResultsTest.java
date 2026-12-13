package com.bidpatch.server.submission.review.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.review.domain.DocumentEvidence;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReviewDemoResultsTest {

	@Test
	void mapsConfirmationAndPreservesEvidenceIdsAndNullableAction() {
		Review review = new Review(5L, 7L, "document-set", Review.Status.READY, null,
				Instant.EPOCH, Instant.EPOCH, Instant.EPOCH);
		ReviewItem item = new ReviewItem(review, 9_007_199_254_740_993L, ReviewItem.Status.NEEDS_CONFIRMATION,
				"적용 여부를 확인해 주세요.", null,
				List.of(new NoticeEvidence(11L, null, "2쪽", "단독 입찰")),
				List.of(new DocumentEvidence(12L, "본문 문단 1", "공동수급 여부")));

		var mapped = ReviewDemoResults.toReviewItem(item);
		assertEquals("9007199254740993", mapped.checklistItemId());
		assertEquals("CHECK", mapped.status());
		assertNull(mapped.nextAction());
		assertEquals("11", mapped.noticeEvidence().getFirst().noticeVersionId());
		assertNull(mapped.noticeEvidence().getFirst().attachmentId());
		assertEquals("12", mapped.documentEvidence().getFirst().documentId());
		assertEquals("공동수급 여부", mapped.documentEvidence().getFirst().excerpt());
	}

	@Test
	void mapsFailureDetailIntoThePublicMessage() {
		var failure = ReviewDemoResults.toFailure(new FailureDetails("DOCUMENT_NOT_FOUND", "제안서.pdf를 다시 올려 주세요.", false));
		assertEquals("DOCUMENT_NOT_FOUND", failure.code());
		assertEquals("제안서.pdf를 다시 올려 주세요.", failure.message());
		assertFalse(failure.retryable());
		assertNull(ReviewDemoResults.toFailure(null));
	}
}
