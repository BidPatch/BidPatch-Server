package com.bidpatch.server.submission.review.service;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.dto.ReviewItemResponse;
import com.bidpatch.server.submission.review.dto.ReviewResultResponse;
import com.bidpatch.server.submission.review.dto.ReviewResultsResponse;
import com.bidpatch.server.submission.review.dto.ReviewRunResponse;
import com.bidpatch.server.submission.review.dto.ReviewStatus;
import com.bidpatch.server.submission.review.repository.ReviewDocumentRepository;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.tracking.repository.OwnedTrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReviewService {

	public static final int DEFAULT_PAGE_SIZE = 20;
	public static final int MAX_PAGE_SIZE = 100;

	private static final FailureDetails COLLECTION_FAILED_FALLBACK = new FailureDetails(
			"NOTICE_COLLECTION_FAILED",
			"공고 원문을 수집하지 못해 서류 검토를 진행할 수 없습니다.",
			true
	);

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final ChecklistRepository checklistRepository;
	private final DocumentRepository documentRepository;
	private final ReviewRepository reviewRepository;
	private final ReviewDocumentRepository reviewDocumentRepository;
	private final ReviewItemRepository reviewItemRepository;

	public ReviewResultsResponse getReviewResults(
			Long userId,
			Long trackedNoticeId,
			Long noticeVersionId,
			Long reviewId,
			Integer limit,
			Long cursor
	) {
		if (trackedNoticeId == null || trackedNoticeId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "trackedNoticeId 값이 올바르지 않습니다.");
		}
		if (noticeVersionId != null && noticeVersionId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "noticeVersionId 값이 올바르지 않습니다.");
		}
		if (reviewId != null && reviewId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "reviewId 값이 올바르지 않습니다.");
		}
		int pageSize = limit == null ? DEFAULT_PAGE_SIZE : limit;
		if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "limit은 1 이상 100 이하이어야 합니다.");
		}
		if (cursor != null && cursor <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "cursor 값이 올바르지 않습니다.");
		}

		OwnedTrackedNotice owned = trackedNoticeRepository.findOwnedActiveById(userId, trackedNoticeId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		Notice notice = owned.notice();

		if (reviewId != null) {
			return getSpecificReview(trackedNoticeId, notice, noticeVersionId, reviewId, pageSize, cursor);
		}

		Optional<NoticeVersion> latestVersion = noticeVersionRepository
				.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId());
		NoticeVersion targetVersion;
		if (noticeVersionId != null) {
			targetVersion = noticeVersionRepository.findByIdAndNotice_Id(noticeVersionId, notice.getId())
					.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		} else {
			if (latestVersion.isEmpty()) {
				return preCollectionResponse(notice);
			}
			targetVersion = latestVersion.get();
		}

		boolean isLatestVersion = latestVersion.isPresent()
				&& targetVersion.getId().equals(latestVersion.get().getId());
		return getVersionReview(trackedNoticeId, targetVersion, isLatestVersion, pageSize, cursor);
	}

	private ReviewResultsResponse getSpecificReview(
			Long trackedNoticeId,
			Notice notice,
			Long requestedVersionId,
			Long reviewId,
			int pageSize,
			Long cursor
	) {
		Review review = reviewRepository.findByIdAndTrackedNoticeId(reviewId, trackedNoticeId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		Checklist checklist = checklistRepository.findById(review.getChecklistId())
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		NoticeVersion version = checklist.getNoticeVersion();
		if (!version.getNotice().getId().equals(notice.getId())) {
			throw new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND);
		}
		if (requestedVersionId != null && !version.getId().equals(requestedVersionId)) {
			throw new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND);
		}
		HistoryPage historyPage = loadHistory(trackedNoticeId, checklist.getId(), pageSize, cursor);
		return buildReviewResponse(version.getId(), review, historyPage);
	}

	private ReviewResultsResponse preCollectionResponse(Notice notice) {
		if (notice.getCollectionStatus() == Notice.CollectionStatus.FAILED) {
			FailureDetails failure = notice.getCollectionFailure() != null
					? notice.getCollectionFailure()
					: COLLECTION_FAILED_FALLBACK;
			return new ReviewResultsResponse(null, ReviewStatus.FAILED, null, List.of(), null, failure);
		}
		return new ReviewResultsResponse(null, ReviewStatus.WAITING_FOR_CHECKLIST, null, List.of(), null, null);
	}

	private ReviewResultsResponse getVersionReview(
			Long trackedNoticeId,
			NoticeVersion version,
			boolean isLatestVersion,
			int pageSize,
			Long cursor
	) {
		String versionId = version.getId().toString();
		Optional<Checklist> foundChecklist = checklistRepository.findByNoticeVersion_Id(version.getId());
		if (foundChecklist.isEmpty()) {
			return new ReviewResultsResponse(versionId, ReviewStatus.WAITING_FOR_CHECKLIST, null, List.of(), null, null);
		}
		Checklist checklist = foundChecklist.get();
		if (checklist.getStatus() == Checklist.Status.QUEUED || checklist.getStatus() == Checklist.Status.RUNNING) {
			return new ReviewResultsResponse(versionId, ReviewStatus.WAITING_FOR_CHECKLIST, null, List.of(), null, null);
		}
		if (checklist.getStatus() == Checklist.Status.FAILED) {
			return new ReviewResultsResponse(versionId, ReviewStatus.FAILED, null, List.of(), null, checklist.getFailure());
		}

		HistoryPage historyPage = loadHistory(trackedNoticeId, checklist.getId(), pageSize, cursor);

		if (isLatestVersion) {
			List<Document> currentDocuments = documentRepository.findCurrentDocumentsOrderByIdAsc(trackedNoticeId);
			if (currentDocuments.isEmpty()) {
				return new ReviewResultsResponse(
						versionId, ReviewStatus.NO_UPLOADS, null, historyPage.items(), historyPage.nextCursor(), null);
			}
			String currentHash = ReviewAnalysisService.documentSetHash(currentDocuments);
			Optional<Review> matched = reviewRepository.findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(
					trackedNoticeId, checklist.getId(), currentHash);
			if (matched.isEmpty()) {
				return new ReviewResultsResponse(
						versionId, ReviewStatus.NOT_REQUESTED, null, historyPage.items(), historyPage.nextCursor(), null);
			}
			return buildReviewResponse(version.getId(), matched.get(), historyPage);
		}

		Optional<Review> latestSaved = reviewRepository.findFirstByTrackedNoticeIdAndChecklistIdOrderByIdDesc(
				trackedNoticeId, checklist.getId());
		if (latestSaved.isEmpty()) {
			return new ReviewResultsResponse(versionId, ReviewStatus.NO_UPLOADS, null, List.of(), null, null);
		}
		return buildReviewResponse(version.getId(), latestSaved.get(), historyPage);
	}

	private ReviewResultsResponse buildReviewResponse(Long noticeVersionId, Review review, HistoryPage historyPage) {
		String versionId = noticeVersionId.toString();
		ReviewStatus status = ReviewStatus.from(review.getStatus());
		ReviewResultResponse result = null;
		FailureDetails failure = null;
		if (review.getStatus() == Review.Status.READY) {
			List<String> documentIds = reviewDocumentRepository
					.findDocumentIdsByReviewIdOrderByDocumentIdAsc(review.getId())
					.stream()
					.map(String::valueOf)
					.toList();
			List<ReviewItem> items = reviewItemRepository.findByReviewIdOrderByChecklistPositionAsc(review.getId());
			List<ReviewItemResponse> itemResponses = items.stream()
					.map(ReviewItemResponse::from)
					.toList();
			result = new ReviewResultResponse(
					review.getId().toString(),
					versionId,
					review.getChecklistId().toString(),
					documentIds,
					review.getCompletedAt(),
					itemResponses
			);
		} else if (review.getStatus() == Review.Status.FAILED) {
			failure = review.getFailure();
		}
		return new ReviewResultsResponse(versionId, status, result, historyPage.items(), historyPage.nextCursor(), failure);
	}

	private HistoryPage loadHistory(Long trackedNoticeId, Long checklistId, int pageSize, Long cursor) {
		Pageable pageRequest = PageRequest.of(0, pageSize + 1);
		List<Review> fetched = cursor == null
				? reviewRepository.findByTrackedNoticeIdAndChecklistIdOrderByIdDesc(
						trackedNoticeId, checklistId, pageRequest)
				: reviewRepository.findByTrackedNoticeIdAndChecklistIdAndIdLessThanOrderByIdDesc(
						trackedNoticeId, checklistId, cursor, pageRequest);
		List<Review> pageRows = fetched.stream().limit(pageSize).toList();
		List<ReviewRunResponse> items = pageRows.stream()
				.map(ReviewRunResponse::from)
				.toList();
		String nextCursor = fetched.size() > pageSize ? pageRows.getLast().getId().toString() : null;
		return new HistoryPage(items, nextCursor);
	}

	private record HistoryPage(List<ReviewRunResponse> items, String nextCursor) {
	}
}
