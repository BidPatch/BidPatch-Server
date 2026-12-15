package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.dto.CreateNoticeImportResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportCandidateRequest;
import com.bidpatch.server.tracking.imports.dto.NoticeImportItemResponse;
import com.bidpatch.server.tracking.imports.dto.NoticeImportResultResponse;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NoticeImportService {

	private static final int MAX_CANDIDATES = 100;
	private final NoticeImportRepository noticeImportRepository;
	private final NoticeImportItemRepository noticeImportItemRepository;
	private final UserRepository userRepository;
	private final G2bNoticeClient g2bNoticeClient;

	@Transactional
	public CreateNoticeImportResponse createNoticeImport(
			Long userId,
			String idempotencyKey,
			List<NoticeImportCandidateRequest> candidates
	) {
		if (idempotencyKey == null || idempotencyKey.isEmpty() || idempotencyKey.length() > 255
				|| idempotencyKey.chars().anyMatch(value -> value < 33 || value > 126)) {
			throw NoticeImportException.invalidRequest();
		}
		List<NoticeImportCandidateRequest> normalized = normalizeCandidates(candidates);
		byte[] payload = normalized.stream()
				.map(candidate -> candidate.noticeNumber() + ":" + Objects.toString(candidate.officialRevision(), ""))
				.collect(Collectors.joining("\n")).getBytes(StandardCharsets.UTF_8);
		String fingerprint = sha256(payload);

		// Holding the account row serializes creation for a given user before the unique index is reached.
		if (userRepository.findByIdForUpdate(userId).isEmpty()) {
			throw NoticeImportException.userNotFound();
		}
		Optional<NoticeImport> existing = noticeImportRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
		if (existing.isPresent()) {
			NoticeImport job = existing.get();
			if (!fingerprint.equals(job.getRequestFingerprint())) {
				throw NoticeImportException.idempotencyConflict();
			}
			return CreateNoticeImportResponse.from(job.getId(), job.getStatus());
		}

		if (!g2bNoticeClient.isConfigured()) {
			throw NoticeImportException.g2bNotConfigured();
		}
		Instant now = Instant.now();
		NoticeImport job = noticeImportRepository.save(new NoticeImport(
				userId, NoticeImport.Status.QUEUED, idempotencyKey, fingerprint, null, now, now));
		List<NoticeImportItem> requested = new ArrayList<>(normalized.size());
		for (int i = 0; i < normalized.size(); i++) {
			NoticeImportCandidateRequest candidate = normalized.get(i);
			requested.add(new NoticeImportItem(job, i, candidate.noticeNumber(), candidate.officialRevision(),
					null, null, null));
		}
		noticeImportItemRepository.saveAll(requested);
		return CreateNoticeImportResponse.from(job.getId(), job.getStatus());
	}

	@Transactional(readOnly = true)
	public NoticeImportResultResponse getNoticeImportResult(Long userId, Long importId) {
		NoticeImport job = noticeImportRepository.findByIdAndUserId(importId, userId)
				.orElseThrow(NoticeImportException::notFound);
		List<NoticeImportItemResponse> items = job.getStatus() == NoticeImport.Status.QUEUED
				|| job.getStatus() == NoticeImport.Status.RUNNING ? null
				: noticeImportItemRepository.findByNoticeImport_IdOrderByPositionAsc(importId).stream()
						.map(NoticeImportItemResponse::from).toList();
		return NoticeImportResultResponse.from(job, items);
	}

	private static List<NoticeImportCandidateRequest> normalizeCandidates(List<NoticeImportCandidateRequest> candidates) {
		if (candidates == null || candidates.isEmpty() || candidates.size() > MAX_CANDIDATES) {
			throw NoticeImportException.invalidRequest();
		}
		List<NoticeImportCandidateRequest> normalized = new ArrayList<>(candidates.size());
		for (NoticeImportCandidateRequest candidate : candidates) {
			if (candidate == null || candidate.noticeNumber() == null
					|| !candidate.noticeNumber().matches("[A-Za-z0-9-]{1,64}")) {
				throw NoticeImportException.invalidRequest();
			}
			String revision = candidate.officialRevision();
			if (revision != null && !revision.matches("[0-9]{1,3}")) {
				throw NoticeImportException.invalidRequest();
			}
			normalized.add(new NoticeImportCandidateRequest(candidate.noticeNumber().toUpperCase(Locale.ROOT), revision));
		}
		return normalized;
	}

	private static String sha256(byte[] payload) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}
}
