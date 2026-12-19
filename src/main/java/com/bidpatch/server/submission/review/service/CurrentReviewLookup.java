package com.bidpatch.server.submission.review.service;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.dto.ReviewStatus;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 화면과 알림에서 같은 활성 서류 집합을 사용한다. 최근에 저장된 검토는 이력 조회 전용이다. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CurrentReviewLookup {

	private final DocumentRepository documentRepository;
	private final ReviewRepository reviewRepository;

	/** 새 공식 차수의 원본을 받는 도중에도 이전 버전을 현재 근거로 사용하지 않는다. */
	public static boolean supportsNotification(NoticeVersion version) {
		if (version == null || version.getNotice().getStatus() == Notice.Status.ENDED) {
			return false;
		}
		String collecting = version.getNotice().getCollectionRevision();
		return collecting == null || collecting.equals(version.getOfficialRevision());
	}

	public Match find(Long trackedNoticeId, Checklist checklist) {
		if (checklist == null || checklist.getStatus() != Checklist.Status.READY) {
			return new Match(checklist != null && checklist.getStatus() == Checklist.Status.FAILED
					? ReviewStatus.FAILED : ReviewStatus.WAITING_FOR_CHECKLIST, null);
		}
		List<Document> documents = documentRepository.findCurrentDocumentsOrderByIdAsc(trackedNoticeId);
		if (documents.isEmpty()) {
			return new Match(ReviewStatus.NO_UPLOADS, null);
		}
		String hash = ReviewAnalysisService.documentSetHash(documents);
		return reviewRepository.findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(
						trackedNoticeId, checklist.getId(), hash)
				.map(review -> new Match(ReviewStatus.from(review.getStatus()), review))
				.orElseGet(() -> new Match(ReviewStatus.NOT_REQUESTED, null));
	}

	public record Match(ReviewStatus status, Review review) {
	}
}
