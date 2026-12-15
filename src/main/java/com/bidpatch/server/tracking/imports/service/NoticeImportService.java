package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.user.domain.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NoticeImportService {

	private static final int MAX_CANDIDATES = 100;
	private final NoticeImportRepository imports;
	private final NoticeImportItemRepository items;
	private final EntityManager entityManager;
	private final G2bNoticeClient client;

	public NoticeImportService(NoticeImportRepository imports, NoticeImportItemRepository items,
			EntityManager entityManager, G2bNoticeClient client) {
		this.imports = imports;
		this.items = items;
		this.entityManager = entityManager;
		this.client = client;
	}

	@Transactional
	public StartResult start(Long userId, String key, List<Candidate> candidates) {
		if (key == null || key.isEmpty() || key.length() > 255
				|| key.chars().anyMatch(value -> value < 33 || value > 126)) {
			throw new InvalidRequestException("유효한 Idempotency-Key 헤더가 필요합니다.");
		}
		List<Candidate> normalized = normalize(candidates);
		byte[] payload = normalized.stream()
				.map(candidate -> candidate.noticeNumber() + ":" + Objects.toString(candidate.officialRevision(), ""))
				.collect(Collectors.joining("\n")).getBytes(StandardCharsets.UTF_8);
		String fingerprint;
		try {
			fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}

		// Holding the account row serializes creation for a given user before the unique index is reached.
		if (entityManager.find(User.class, userId, LockModeType.PESSIMISTIC_WRITE) == null) {
			throw new UserNotFoundException();
		}
		Optional<NoticeImport> existing = imports.findByUserIdAndIdempotencyKey(userId, key);
		if (existing.isPresent()) {
			NoticeImport job = existing.get();
			if (!fingerprint.equals(job.getRequestFingerprint())) {
				throw new IdempotencyConflictException();
			}
			return new StartResult(job.getId(), job.getStatus());
		}

		if (!client.isConfigured()) {
			throw new UnavailableException();
		}
		Instant now = Instant.now();
		NoticeImport job = imports.save(new NoticeImport(userId, NoticeImport.Status.QUEUED, key,
				fingerprint, null, now, now));
		List<NoticeImportItem> requested = new ArrayList<>(normalized.size());
		for (int i = 0; i < normalized.size(); i++) {
			Candidate candidate = normalized.get(i);
			requested.add(new NoticeImportItem(job, i, candidate.noticeNumber(), candidate.officialRevision(),
					null, null, null));
		}
		items.saveAll(requested);
		return new StartResult(job.getId(), job.getStatus());
	}

	@Transactional(readOnly = true)
	public Optional<ImportResult> find(Long userId, Long importId) {
		return imports.findByIdAndUserId(importId, userId).map(job -> {
			List<ItemResult> result = job.getStatus() == NoticeImport.Status.QUEUED
					|| job.getStatus() == NoticeImport.Status.RUNNING ? null
					: items.findByNoticeImport_IdOrderByPositionAsc(importId).stream()
							.map(item -> new ItemResult(item.getNoticeNumber(), item.getObservedRevision(), item.getConfirmedRevision(),
									item.getCollectedRevision(), item.getOutcome(), item.getTrackedNoticeId(), item.getReasonCode())).toList();
			return new ImportResult(job.getId(), job.getStatus(), result, job.getFailure());
		});
	}

	private static List<Candidate> normalize(List<Candidate> candidates) {
		if (candidates == null || candidates.isEmpty() || candidates.size() > MAX_CANDIDATES) {
			throw new InvalidRequestException("가져올 공고를 1개 이상 100개 이하로 선택해야 합니다.");
		}
		List<Candidate> normalized = new ArrayList<>(candidates.size());
		for (Candidate candidate : candidates) {
			if (candidate == null || candidate.noticeNumber() == null
					|| !candidate.noticeNumber().matches("[A-Za-z0-9-]{1,64}")) {
				throw new InvalidRequestException("유효한 공고번호가 필요합니다.");
			}
			String revision = candidate.officialRevision();
			if (revision != null && !revision.matches("[0-9]{1,3}")) {
				throw new InvalidRequestException("공고 차수는 1~3자리 숫자 문자열이어야 합니다.");
			}
			normalized.add(new Candidate(candidate.noticeNumber().toUpperCase(Locale.ROOT), revision));
		}
		return normalized;
	}

	public record Candidate(String noticeNumber, String officialRevision) { }
	public record StartResult(Long importId, NoticeImport.Status status) { }
	public record ImportResult(Long importId, NoticeImport.Status status, List<ItemResult> items,
			FailureDetails failure) { }
	public record ItemResult(String noticeNumber, String observedRevision, String confirmedRevision, String collectedRevision,
			NoticeImportItem.Outcome outcome, Long trackedNoticeId, String reasonCode) { }

	public static final class UnavailableException extends RuntimeException {
		public UnavailableException() {
			super("조달청 OpenAPI 인증키를 설정해야 합니다.");
		}
	}

	public static final class InvalidRequestException extends RuntimeException {
		public InvalidRequestException(String message) {
			super(message);
		}
	}

	public static final class IdempotencyConflictException extends RuntimeException {
		public IdempotencyConflictException() {
			super("같은 Idempotency-Key로 다른 공고를 요청할 수 없습니다.");
		}
	}

	public static final class UserNotFoundException extends RuntimeException { }
}
