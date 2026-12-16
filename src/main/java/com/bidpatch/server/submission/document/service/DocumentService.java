package com.bidpatch.server.submission.document.service;

import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.dto.DocumentPageResponse;
import com.bidpatch.server.submission.document.dto.DocumentResponse;
import com.bidpatch.server.submission.document.dto.DownloadedDocument;
import com.bidpatch.server.submission.document.dto.UploadDocumentResponse;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class DocumentService {

	public static final String IDEMPOTENCY_KEY_PATTERN = "[\\x21-\\x7E]{1,255}";
	public static final int DEFAULT_PAGE_SIZE = 20;
	public static final int MAX_PAGE_SIZE = 100;

	private static final Pattern IDEMPOTENCY_KEY_REGEX = Pattern.compile(IDEMPOTENCY_KEY_PATTERN);

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final DocumentRepository documentRepository;
	private final DocumentStorage documentStorage;
	private final TransactionOperations transactionOperations;

	public UploadDocumentResponse uploadDocument(
			Long userId,
			Long trackedNoticeId,
			String idempotencyKey,
			Long replacesDocumentId,
			MultipartFile file
	) {
		if (idempotencyKey == null || !IDEMPOTENCY_KEY_REGEX.matcher(idempotencyKey).matches()) {
			throw DocumentException.invalidRequest("유효한 Idempotency-Key 헤더가 필요합니다.");
		}
		if (replacesDocumentId != null && replacesDocumentId <= 0) {
			throw DocumentException.invalidRequest("replacesDocumentId 값이 올바르지 않습니다.");
		}
		// Reject unauthorized or inactive tracked notices before staging a large file to disk.
		if (trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(trackedNoticeId, userId).isEmpty()) {
			throw DocumentException.notFound();
		}
		// Pre-check replacement target only for new Idempotency-Keys so retries of already-completed replacements still replay.
		if (replacesDocumentId != null
				&& documentRepository.findByTrackedNoticeIdAndIdempotencyKey(trackedNoticeId, idempotencyKey).isEmpty()) {
			Document target = documentRepository.findByIdAndTrackedNoticeId(replacesDocumentId, trackedNoticeId)
					.orElseThrow(DocumentException::notFound);
			if (target.isDeleted() || documentRepository.existsByReplacesDocument_Id(target.getId())) {
				throw DocumentException.documentNotCurrent();
			}
		}

		// Stream and validate PDF outside any DB transaction to avoid holding a DB connection during file I/O.
		DocumentStorage.StagedDocument staged = documentStorage.stagePdf(trackedNoticeId, file);
		String fingerprint = requestFingerprint(staged.contentSha256(), staged.fileName(), replacesDocumentId);

		UploadResult result;
		try {
			result = transactionOperations.execute(status -> persistUpload(
					userId, trackedNoticeId, idempotencyKey, replacesDocumentId, staged, fingerprint));
		} finally {
			documentStorage.deleteQuietly(staged.stagingPath());
		}

		if (result == null) {
			throw DocumentException.storageUnavailable();
		}
		if (result.created()) {
			scheduleReviewIfReady(trackedNoticeId);
		}
		return result.response();
	}

	@Transactional(readOnly = true)
	public DocumentPageResponse getDocuments(Long userId, Long trackedNoticeId, Integer limit, Long cursor) {
		int pageSize = limit == null ? DEFAULT_PAGE_SIZE : limit;
		if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
			throw DocumentException.invalidRequest("limit은 1 이상 100 이하이어야 합니다.");
		}
		if (cursor != null && cursor <= 0) {
			throw DocumentException.invalidRequest("cursor 값이 올바르지 않습니다.");
		}
		if (trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(trackedNoticeId, userId).isEmpty()) {
			throw DocumentException.notFound();
		}

		Pageable pageRequest = PageRequest.of(0, pageSize + 1);
		List<Document> results = cursor == null
				? documentRepository.findByTrackedNoticeIdAndDeletedAtIsNullOrderByIdDesc(trackedNoticeId, pageRequest)
				: documentRepository.findByTrackedNoticeIdAndDeletedAtIsNullAndIdLessThanOrderByIdDesc(
						trackedNoticeId, cursor, pageRequest);
		List<Document> rows = results.stream().limit(pageSize).toList();
		Set<Long> supersededIds = rows.isEmpty()
				? Set.of()
				: documentRepository.findSupersededDocumentIds(rows.stream().map(Document::getId).toList());
		List<DocumentResponse> items = rows.stream()
				.map(document -> DocumentResponse.from(document, !supersededIds.contains(document.getId())))
				.toList();
		String nextCursor = results.size() > pageSize ? rows.getLast().getId().toString() : null;
		return new DocumentPageResponse(items, nextCursor);
	}

	@Transactional
	public void deleteDocument(Long userId, Long trackedNoticeId, Long documentId) {
		trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(trackedNoticeId, userId)
				.orElseThrow(DocumentException::notFound);
		Document document = documentRepository.findByIdAndTrackedNoticeId(documentId, trackedNoticeId)
				.orElseThrow(DocumentException::notFound);
		if (document.isDeleted()) {
			return;
		}
		document.softDelete(Instant.now());
		runAfterCommit(() -> scheduleReviewIfReady(trackedNoticeId));
	}

	@Transactional(readOnly = true)
	public DownloadedDocument downloadDocument(Long userId, Long trackedNoticeId, Long documentId) {
		if (trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(trackedNoticeId, userId).isEmpty()) {
			throw DocumentException.notFound();
		}
		Document document = documentRepository.findByIdAndTrackedNoticeId(documentId, trackedNoticeId)
				.orElseThrow(DocumentException::notFound);
		if (document.isDeleted()) {
			throw DocumentException.notFound();
		}
		return documentStorage.loadResource(document.getStorageKey(), document.getFileName());
	}

	private UploadResult persistUpload(
			Long userId,
			Long trackedNoticeId,
			String idempotencyKey,
			Long replacesDocumentId,
			DocumentStorage.StagedDocument staged,
			String fingerprint
	) {
		trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(trackedNoticeId, userId)
				.orElseThrow(DocumentException::notFound);

		Optional<Document> existing = documentRepository.findByTrackedNoticeIdAndIdempotencyKey(
				trackedNoticeId, idempotencyKey);
		if (existing.isPresent()) {
			Document previous = existing.get();
			if (!fingerprint.equals(previous.getRequestFingerprint())) {
				throw DocumentException.idempotencyConflict();
			}
			boolean isCurrent = !previous.isDeleted()
					&& !documentRepository.existsByReplacesDocument_Id(previous.getId());
			return new UploadResult(new UploadDocumentResponse(DocumentResponse.from(previous, isCurrent)), false);
		}

		Document target = null;
		if (replacesDocumentId != null) {
			target = documentRepository.findByIdAndTrackedNoticeId(replacesDocumentId, trackedNoticeId)
					.orElseThrow(DocumentException::notFound);
			if (target.isDeleted() || documentRepository.existsByReplacesDocument_Id(target.getId())) {
				throw DocumentException.documentNotCurrent();
			}
		}

		long currentTotalBytes = documentRepository.sumCurrentSizeBytes(trackedNoticeId);
		long replacedBytes = target == null ? 0L : target.getSizeBytes();
		long retainedBytes = Math.max(0L, currentTotalBytes - replacedBytes);
		if (staged.sizeBytes() > documentStorage.maxNoticeBytes() - retainedBytes) {
			throw DocumentException.fileTooLarge("공고당 유효 서류 총 용량은 최대 300MB를 초과할 수 없습니다.");
		}

		DocumentStorage.CommittedFile committed = documentStorage.commitStaged(trackedNoticeId, staged);
		registerRollbackFileCleanup(committed.filePath());

		Document saved;
		try {
			saved = documentRepository.saveAndFlush(new Document(
					trackedNoticeId,
					target,
					staged.fileName(),
					staged.mediaType(),
					staged.sizeBytes(),
					committed.storageKey(),
					idempotencyKey,
					fingerprint,
					Instant.now(),
					null
			));
		} catch (RuntimeException exception) {
			if (!TransactionSynchronizationManager.isSynchronizationActive()) {
				documentStorage.deleteQuietly(committed.filePath());
			}
			throw exception;
		}
		return new UploadResult(new UploadDocumentResponse(DocumentResponse.from(saved, true)), true);
	}

	private void registerRollbackFileCleanup(Path committedPath) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCompletion(int status) {
				if (status != STATUS_COMMITTED) {
					documentStorage.deleteQuietly(committedPath);
				}
			}
		});
	}

	private void runAfterCommit(Runnable action) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			action.run();
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				action.run();
			}
		});
	}

	private void scheduleReviewIfReady(Long trackedNoticeId) {
		// TODO(submission.review): FastAPI 분석 연동 구현 시 최신 체크리스트가 READY이고
		// 현재 유효 문서 집합이 변경된 경우 새 서류 검토(reviews·review_documents·analysis_attempts)를
		// 트랜잭션 커밋 이후 비동기로 예약한다.
	}

	private static String requestFingerprint(String contentSha256, String fileName, Long replacesDocumentId) {
		String payload = contentSha256 + "\n" + fileName + "\n" + Objects.toString(replacesDocumentId, "");
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private record UploadResult(UploadDocumentResponse response, boolean created) {}
}
