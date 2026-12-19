package com.bidpatch.server.submission.review.service;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AnalysisDocumentEvidence;
import com.bidpatch.server.analysis.dto.AnalysisNoticeEvidence;
import com.bidpatch.server.analysis.dto.AnalysisReviewItem;
import com.bidpatch.server.analysis.dto.DocumentReviewAnalysisResult;
import com.bidpatch.server.analysis.exception.AnalysisResultValidationException;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.DocumentEvidence;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.dto.StartReviewResponse;
import com.bidpatch.server.submission.review.repository.ReviewDocumentRepository;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewAnalysisService {

	public static final Duration ATTEMPT_TIMEOUT = Duration.ofMinutes(15);

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final ChecklistRepository checklistRepository;
	private final ChecklistItemRepository checklistItemRepository;
	private final DocumentRepository documentRepository;
	private final ReviewRepository reviewRepository;
	private final ReviewDocumentRepository reviewDocumentRepository;
	private final ReviewItemRepository reviewItemRepository;
	private final AnalysisAttemptRepository analysisAttemptRepository;
	private final Clock clock;

	@Autowired
	public ReviewAnalysisService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			ChecklistRepository checklistRepository,
			ChecklistItemRepository checklistItemRepository,
			DocumentRepository documentRepository,
			ReviewRepository reviewRepository,
			ReviewDocumentRepository reviewDocumentRepository,
			ReviewItemRepository reviewItemRepository,
			AnalysisAttemptRepository analysisAttemptRepository
	) {
		this(
				trackedNoticeRepository,
				noticeVersionRepository,
				checklistRepository,
				checklistItemRepository,
				documentRepository,
				reviewRepository,
				reviewDocumentRepository,
				reviewItemRepository,
				analysisAttemptRepository,
				Clock.systemUTC()
		);
	}

	ReviewAnalysisService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			ChecklistRepository checklistRepository,
			ChecklistItemRepository checklistItemRepository,
			DocumentRepository documentRepository,
			ReviewRepository reviewRepository,
			ReviewDocumentRepository reviewDocumentRepository,
			ReviewItemRepository reviewItemRepository,
			AnalysisAttemptRepository analysisAttemptRepository,
			Clock clock
	) {
		this.trackedNoticeRepository = trackedNoticeRepository;
		this.noticeVersionRepository = noticeVersionRepository;
		this.checklistRepository = checklistRepository;
		this.checklistItemRepository = checklistItemRepository;
		this.documentRepository = documentRepository;
		this.reviewRepository = reviewRepository;
		this.reviewDocumentRepository = reviewDocumentRepository;
		this.reviewItemRepository = reviewItemRepository;
		this.analysisAttemptRepository = analysisAttemptRepository;
		this.clock = clock;
	}

	@Transactional
	public StartReviewOutcome enqueueReviewForLatest(Long userId, Long trackedNoticeId) {
		if (trackedNoticeId == null || trackedNoticeId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "trackedNoticeId 값이 올바르지 않습니다.");
		}
		TrackedNotice tracked = trackedNoticeRepository
				.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(trackedNoticeId, userId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));

		NoticeVersion latest = noticeVersionRepository
				.findFirstByNotice_IdOrderByVersionNumberDesc(tracked.getNoticeId())
				.orElseThrow(() -> new ApplicationException(ErrorCode.CHECKLIST_NOT_READY));
		Checklist checklist = checklistRepository.findByNoticeVersion_Id(latest.getId())
				.filter(candidate -> candidate.getStatus() == Checklist.Status.READY)
				.orElseThrow(() -> new ApplicationException(ErrorCode.CHECKLIST_NOT_READY));
		if (!checklistItemRepository.existsByChecklist_Id(checklist.getId())) {
			throw new ApplicationException(ErrorCode.CHECKLIST_NOT_READY, "검토할 체크리스트 항목이 없습니다.");
		}
		return enqueueForChecklist(
				trackedNoticeId, checklist, latest.getId(), clock.instant(), true, Review.TriggerSource.MANUAL);
	}

	@Transactional
	public Optional<StartReviewOutcome> enqueueReviewIfDocumentsExist(
			Long trackedNoticeId,
			Checklist readyChecklist,
			Instant now
	) {
		if (trackedNoticeId == null || trackedNoticeId <= 0
				|| readyChecklist == null
				|| readyChecklist.getStatus() != Checklist.Status.READY) {
			return Optional.empty();
		}
		TrackedNotice tracked = trackedNoticeRepository.findByIdForUpdate(trackedNoticeId).orElse(null);
		if (tracked == null || tracked.getUntrackedAt() != null) {
			return Optional.empty();
		}
		if (!checklistItemRepository.existsByChecklist_Id(readyChecklist.getId())) {
			return Optional.empty();
		}
		StartReviewOutcome outcome = enqueueForChecklist(
				trackedNoticeId,
				readyChecklist,
				readyChecklist.getNoticeVersion().getId(),
				now,
				false,
				Review.TriggerSource.AUTO_REVISION
		);
		return Optional.ofNullable(outcome);
	}

	@Transactional
	public Optional<StartReviewOutcome> enqueueReviewIfDocumentsExist(
			Long trackedNoticeId,
			Long checklistId,
			Instant now
	) {
		if (trackedNoticeId == null || trackedNoticeId <= 0 || checklistId == null || checklistId <= 0) {
			return Optional.empty();
		}
		TrackedNotice tracked = trackedNoticeRepository.findByIdForUpdate(trackedNoticeId).orElse(null);
		if (tracked == null || tracked.getUntrackedAt() != null) {
			return Optional.empty();
		}
		Checklist readyChecklist = checklistRepository.findById(checklistId).orElse(null);
		if (readyChecklist == null || readyChecklist.getStatus() != Checklist.Status.READY) {
			return Optional.empty();
		}
		if (!checklistItemRepository.existsByChecklist_Id(readyChecklist.getId())) {
			return Optional.empty();
		}
		StartReviewOutcome outcome = enqueueForChecklist(
				trackedNoticeId,
				readyChecklist,
				readyChecklist.getNoticeVersion().getId(),
				now,
				false,
				Review.TriggerSource.AUTO_REVISION
		);
		return Optional.ofNullable(outcome);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void applyDocumentReviewResult(
			Review review,
			DocumentReviewAnalysisResult result,
			Instant now
	) {
		if (review.getStatus() == Review.Status.READY
				|| reviewItemRepository.existsByReview_Id(review.getId())) {
			return;
		}
		if (result == null) {
			throw new AnalysisResultValidationException("서류 검토 분석 결과가 비어 있습니다.");
		}
		Long expectedReviewId = review.getId();
		Long actualReviewId = parsePositiveId(result.reviewId(), "reviewId");
		if (!expectedReviewId.equals(actualReviewId)) {
			throw new AnalysisResultValidationException("서류 검토 분석 결과의 검토 ID가 일치하지 않습니다.");
		}
		if (result.items() == null) {
			throw new AnalysisResultValidationException("서류 검토 항목 목록이 누락되었습니다.");
		}

		Checklist checklist = checklistRepository.findById(review.getChecklistId())
				.orElseThrow(() -> new AnalysisResultValidationException("기준 체크리스트를 찾을 수 없습니다."));
		if (checklist.getStatus() != Checklist.Status.READY) {
			throw new AnalysisResultValidationException("기준 체크리스트가 READY 상태가 아닙니다.");
		}

		List<ChecklistItem> checklistItems = checklistItemRepository
				.findByChecklist_IdOrderByPositionAsc(checklist.getId());
		Map<Long, ChecklistItem> expectedById = new LinkedHashMap<>(checklistItems.size());
		for (ChecklistItem item : checklistItems) {
			expectedById.put(item.getId(), item);
		}

		Set<Long> pinnedDocumentIds = new HashSet<>(
				reviewDocumentRepository.findDocumentIdsByReviewIdOrderByDocumentIdAsc(expectedReviewId));
		if (pinnedDocumentIds.isEmpty()) {
			throw new AnalysisResultValidationException("검토에 고정된 업로드 문서가 없습니다.");
		}

		Map<Long, ReviewItem> builtByChecklistItemId = new HashMap<>(checklistItems.size());
		for (AnalysisReviewItem raw : result.items()) {
			if (raw == null) {
				throw new AnalysisResultValidationException("서류 검토 항목이 비어 있습니다.");
			}
			Long checklistItemId = parsePositiveId(raw.checklistItemId(), "items.checklistItemId");
			ChecklistItem expectedItem = expectedById.get(checklistItemId);
			if (expectedItem == null) {
				throw new AnalysisResultValidationException("기준 체크리스트에 존재하지 않는 항목 ID입니다: " + checklistItemId);
			}
			if (builtByChecklistItemId.containsKey(checklistItemId)) {
				throw new AnalysisResultValidationException("서류 검토 항목 ID가 중복되었습니다: " + checklistItemId);
			}

			ReviewItem.Status status = parseItemStatus(raw.status());
			String reason = requireNonBlank(raw.reason(), "판단 이유");
			String nextAction = normalizeOptional(raw.nextAction());
			if ((status == ReviewItem.Status.NEEDS_UPDATE || status == ReviewItem.Status.MISSING)
					&& nextAction == null) {
				throw new AnalysisResultValidationException("보완 또는 미확인 항목에는 다음 조치가 필요합니다.");
			}

			List<NoticeEvidence> noticeEvidence = validateNoticeEvidence(raw.noticeEvidence(), expectedItem);
			List<DocumentEvidence> documentEvidence = validateDocumentEvidence(
					raw.documentEvidence(), status, pinnedDocumentIds);

			builtByChecklistItemId.put(
					checklistItemId,
					new ReviewItem(review, checklistItemId, status, reason, nextAction, noticeEvidence, documentEvidence)
			);
		}

		if (builtByChecklistItemId.size() != checklistItems.size()) {
			throw new AnalysisResultValidationException("기준 체크리스트의 모든 항목에 대한 검토 결과가 포함되어야 합니다.");
		}

		List<ReviewItem> orderedItems = new ArrayList<>(checklistItems.size());
		for (ChecklistItem checklistItem : checklistItems) {
			orderedItems.add(builtByChecklistItemId.get(checklistItem.getId()));
		}
		if (!orderedItems.isEmpty()) {
			reviewItemRepository.saveAll(orderedItems);
		}
		review.markReady(now);
	}

	public static String documentSetHash(List<Document> currentDocuments) {
		String payload = "v1:" + currentDocuments.stream()
				.map(Document::getId)
				.sorted()
				.map(String::valueOf)
				.collect(Collectors.joining(","));
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(payload.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private StartReviewOutcome enqueueForChecklist(
			Long trackedNoticeId,
			Checklist checklist,
			Long noticeVersionId,
			Instant now,
			boolean requireDocuments,
			Review.TriggerSource triggerSource
	) {
		List<Document> currentDocuments = documentRepository.findCurrentDocumentsOrderByIdAsc(trackedNoticeId);
		if (currentDocuments.isEmpty()) {
			if (requireDocuments) {
				throw new ApplicationException(ErrorCode.NO_UPLOADED_DOCUMENTS);
			}
			return null;
		}

		String hash = documentSetHash(currentDocuments);
		Optional<Review> existingOpt = reviewRepository
				.findByTrackedNoticeIdAndChecklistIdAndDocumentSetHash(trackedNoticeId, checklist.getId(), hash);
		if (existingOpt.isPresent()) {
			Review existing = existingOpt.get();
			if (existing.getStatus() == Review.Status.READY) {
				return new StartReviewOutcome(StartReviewResponse.from(existing, noticeVersionId), true);
			}
			if (existing.getStatus() == Review.Status.QUEUED || existing.getStatus() == Review.Status.RUNNING) {
				return new StartReviewOutcome(StartReviewResponse.from(existing, noticeVersionId), false);
			}
			Review locked = reviewRepository.findByIdForUpdate(existing.getId())
					.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
			if (locked.getStatus() == Review.Status.READY) {
				return new StartReviewOutcome(StartReviewResponse.from(locked, noticeVersionId), true);
			}
			if (locked.getStatus() == Review.Status.QUEUED || locked.getStatus() == Review.Status.RUNNING) {
				return new StartReviewOutcome(StartReviewResponse.from(locked, noticeVersionId), false);
			}
			int nextAttemptNumber = analysisAttemptRepository
					.findFirstByReviewIdOrderByAttemptNumberDesc(locked.getId())
					.map(attempt -> attempt.getAttemptNumber() + 1)
					.orElse(1);
			locked.updateTriggerSource(triggerSource);
			locked.requeue(now);
			AnalysisAttempt retryAttempt = AnalysisAttempt.queuedForReview(
					locked.getId(),
					nextAttemptNumber,
					now,
					now,
					now.plus(ATTEMPT_TIMEOUT)
			);
			analysisAttemptRepository.save(retryAttempt);
			return new StartReviewOutcome(StartReviewResponse.from(locked, noticeVersionId), false);
		}

		Review savedReview = reviewRepository.saveAndFlush(
				Review.queued(trackedNoticeId, checklist.getId(), hash, triggerSource, now));
		List<ReviewDocument> pinned = new ArrayList<>(currentDocuments.size());
		for (Document document : currentDocuments) {
			pinned.add(new ReviewDocument(savedReview, document.getId()));
		}
		reviewDocumentRepository.saveAll(pinned);
		AnalysisAttempt firstAttempt = AnalysisAttempt.queuedForReview(
				savedReview.getId(),
				1,
				now,
				now,
				now.plus(ATTEMPT_TIMEOUT)
		);
		analysisAttemptRepository.save(firstAttempt);
		return new StartReviewOutcome(StartReviewResponse.from(savedReview, noticeVersionId), false);
	}

	private List<NoticeEvidence> validateNoticeEvidence(
			List<AnalysisNoticeEvidence> rawEvidence,
			ChecklistItem expectedItem
	) {
		if (rawEvidence == null || rawEvidence.isEmpty()) {
			throw new AnalysisResultValidationException("검토 항목의 공고 원문 근거가 누락되었습니다.");
		}
		Set<NoticeEvidence> allowedEvidence = Set.copyOf(expectedItem.getEvidence());
		List<NoticeEvidence> validated = new ArrayList<>(rawEvidence.size());
		for (AnalysisNoticeEvidence raw : rawEvidence) {
			if (raw == null) {
				throw new AnalysisResultValidationException("공고 원문 근거 항목이 비어 있습니다.");
			}
			Long versionId = parsePositiveId(raw.noticeVersionId(), "noticeEvidence.noticeVersionId");
			Long attachmentId = raw.attachmentId() == null
					? null
					: parsePositiveId(raw.attachmentId(), "noticeEvidence.attachmentId");
			String location = requireNonBlank(raw.location(), "공고 근거 위치");
			String excerpt = requireNonBlank(raw.excerpt(), "공고 근거 발췌문");
			NoticeEvidence candidate = new NoticeEvidence(versionId, attachmentId, location, excerpt);
			if (!allowedEvidence.contains(candidate)) {
				throw new AnalysisResultValidationException("검토 항목의 공고 근거가 기준 체크리스트와 일치하지 않습니다.");
			}
			validated.add(candidate);
		}
		return List.copyOf(validated);
	}

	private List<DocumentEvidence> validateDocumentEvidence(
			List<AnalysisDocumentEvidence> rawEvidence,
			ReviewItem.Status status,
			Set<Long> pinnedDocumentIds
	) {
		if (rawEvidence == null) {
			throw new AnalysisResultValidationException("업로드 문서 근거 목록이 누락되었습니다.");
		}
		if ((status == ReviewItem.Status.SATISFIED || status == ReviewItem.Status.NEEDS_UPDATE)
				&& rawEvidence.isEmpty()) {
			throw new AnalysisResultValidationException("충족 또는 보완 필요 항목에는 업로드 문서 근거가 필요합니다.");
		}
		List<DocumentEvidence> validated = new ArrayList<>(rawEvidence.size());
		for (AnalysisDocumentEvidence raw : rawEvidence) {
			if (raw == null) {
				throw new AnalysisResultValidationException("업로드 문서 근거 항목이 비어 있습니다.");
			}
			Long documentId = parsePositiveId(raw.documentId(), "documentEvidence.documentId");
			if (!pinnedDocumentIds.contains(documentId)) {
				throw new AnalysisResultValidationException("이 검토에 고정되지 않은 문서 ID입니다: " + documentId);
			}
			String location = requireNonBlank(raw.location(), "문서 근거 위치");
			String excerpt = requireNonBlank(raw.excerpt(), "문서 근거 발췌문");
			validated.add(new DocumentEvidence(documentId, location, excerpt));
		}
		return List.copyOf(validated);
	}

	private static ReviewItem.Status parseItemStatus(String rawStatus) {
		if (rawStatus == null || rawStatus.isBlank()) {
			throw new AnalysisResultValidationException("검토 항목 상태가 비어 있습니다.");
		}
		try {
			return ReviewItem.Status.valueOf(rawStatus.strip());
		} catch (IllegalArgumentException exception) {
			throw new AnalysisResultValidationException("허용되지 않은 검토 항목 상태입니다: " + rawStatus);
		}
	}

	private static Long parsePositiveId(String raw, String fieldName) {
		if (raw == null || raw.isBlank()) {
			throw new AnalysisResultValidationException(fieldName + " 값이 비어 있습니다.");
		}
		try {
			long parsed = Long.parseLong(raw.strip());
			if (parsed <= 0) {
				throw new AnalysisResultValidationException(fieldName + " 값은 양수여야 합니다.");
			}
			return parsed;
		} catch (NumberFormatException exception) {
			throw new AnalysisResultValidationException(fieldName + " 형식이 올바르지 않습니다.");
		}
	}

	private static String requireNonBlank(String value, String label) {
		if (value == null || value.isBlank()) {
			throw new AnalysisResultValidationException(label + "이(가) 비어 있습니다.");
		}
		return value.strip();
	}

	private static String normalizeOptional(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		return value.strip();
	}

	public record StartReviewOutcome(StartReviewResponse response, boolean alreadyReady) {
	}
}
