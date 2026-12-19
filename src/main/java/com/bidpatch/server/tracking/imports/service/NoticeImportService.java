package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.dto.CreateNoticeImportRequest;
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
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NoticeImportService {

	public static final String IDEMPOTENCY_KEY_PATTERN = "[\\x21-\\x7E]{1,255}";
	private static final Pattern IDEMPOTENCY_KEY_REGEX = Pattern.compile(IDEMPOTENCY_KEY_PATTERN);
	private static final Pattern NOTICE_NUMBER_REGEX =
			Pattern.compile(NoticeImportCandidateRequest.NOTICE_NUMBER_PATTERN);
	private static final Pattern OFFICIAL_REVISION_REGEX =
			Pattern.compile(NoticeImportCandidateRequest.OFFICIAL_REVISION_PATTERN);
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
		if (idempotencyKey == null || !IDEMPOTENCY_KEY_REGEX.matcher(idempotencyKey).matches()) {
			throw invalidImportRequest();
		}
		List<NoticeImportCandidateRequest> normalized = normalizeCandidates(candidates);
		String fingerprint = requestFingerprint(normalized);

		// Holding the account row serializes creation for a given user before the unique index is reached.
		if (userRepository.findByIdForUpdate(userId).isEmpty()) {
			throw new ApplicationException(ErrorCode.AUTH_REQUIRED, "BidPatch에 다시 로그인해 주세요.");
		}
		Optional<NoticeImport> existing = noticeImportRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
		if (existing.isPresent()) {
			NoticeImport job = existing.get();
			if (!fingerprint.equals(job.getRequestFingerprint())) {
				throw new ApplicationException(ErrorCode.IDEMPOTENCY_KEY_CONFLICT, "같은 요청 키에 다른 공고 목록을 보낼 수 없습니다.");
			}
			return CreateNoticeImportResponse.from(job.getId(), job.getStatus());
		}

		if (!g2bNoticeClient.isConfigured()) {
			throw new ApplicationException(ErrorCode.G2B_NOT_CONFIGURED);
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
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND, "가져오기 결과를 찾을 수 없습니다."));
		List<NoticeImportItemResponse> items = job.getStatus() == NoticeImport.Status.QUEUED
				|| job.getStatus() == NoticeImport.Status.RUNNING ? null
				: noticeImportItemRepository.findByNoticeImport_IdOrderByPositionAsc(importId).stream()
						.map(NoticeImportItemResponse::from).toList();
		return NoticeImportResultResponse.from(job, items);
	}

	private static List<NoticeImportCandidateRequest> normalizeCandidates(
			List<NoticeImportCandidateRequest> candidates
	) {
		if (candidates == null || candidates.isEmpty()
				|| candidates.size() > CreateNoticeImportRequest.MAX_CANDIDATES) {
			throw invalidImportRequest();
		}
		List<NoticeImportCandidateRequest> normalized = new ArrayList<>(candidates.size());
		for (NoticeImportCandidateRequest candidate : candidates) {
			if (candidate == null || candidate.noticeNumber() == null
					|| !NOTICE_NUMBER_REGEX.matcher(candidate.noticeNumber()).matches()) {
				throw invalidImportRequest();
			}
			String revision = candidate.officialRevision();
			if (revision != null && !OFFICIAL_REVISION_REGEX.matcher(revision).matches()) {
				throw invalidImportRequest();
			}
			normalized.add(candidate.normalized());
		}
		return normalized;
	}

	private static String requestFingerprint(List<NoticeImportCandidateRequest> candidates) {
		// Order and leading zeros must match requests stored before the DTO validation change.
		byte[] payload = candidates.stream()
				.map(candidate -> candidate.noticeNumber() + ":" + Objects.toString(candidate.officialRevision(), ""))
				.collect(Collectors.joining("\n")).getBytes(StandardCharsets.UTF_8);
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private static ApplicationException invalidImportRequest() {
		return new ApplicationException(ErrorCode.INVALID_REQUEST, "공고번호, 차수와 가져오기 요청 키를 확인해 주세요.");
	}
}
