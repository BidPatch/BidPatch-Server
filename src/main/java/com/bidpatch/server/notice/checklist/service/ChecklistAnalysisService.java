package com.bidpatch.server.notice.checklist.service;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AnalysisChecklistItem;
import com.bidpatch.server.analysis.dto.AnalysisNoticeEvidence;
import com.bidpatch.server.analysis.dto.AnalysisSubmissionUnit;
import com.bidpatch.server.analysis.dto.InitialChecklistAnalysisResult;
import com.bidpatch.server.analysis.exception.AnalysisResultValidationException;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ChecklistAnalysisService {

	public static final Duration ATTEMPT_TIMEOUT = Duration.ofMinutes(15);
	private static final int MAX_TITLE_LENGTH = 500;

	private final ChecklistRepository checklistRepository;
	private final ChecklistItemRepository checklistItemRepository;
	private final NoticeAttachmentRepository noticeAttachmentRepository;
	private final AnalysisAttemptRepository analysisAttemptRepository;

	@Transactional(propagation = Propagation.MANDATORY)
	public void enqueueInitialChecklist(NoticeVersion noticeVersion, Instant now) {
		if (noticeVersion.getVersionNumber() != 1) {
			return;
		}
		if (checklistRepository.findByNoticeVersion_Id(noticeVersion.getId()).isPresent()) {
			return;
		}
		Checklist savedChecklist = checklistRepository.save(Checklist.queued(noticeVersion, now));
		AnalysisAttempt attempt = AnalysisAttempt.queuedForChecklist(
				savedChecklist.getId(),
				noticeVersion.getId(),
				1,
				now,
				now,
				now.plus(ATTEMPT_TIMEOUT)
		);
		analysisAttemptRepository.save(attempt);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void applyInitialChecklistResult(
			Checklist checklist,
			InitialChecklistAnalysisResult result,
			Instant now
	) {
		if (checklist.getStatus() == Checklist.Status.READY
				|| checklistItemRepository.existsByChecklist_Id(checklist.getId())) {
			return;
		}
		if (result == null) {
			throw new AnalysisResultValidationException("체크리스트 분석 결과가 비어 있습니다.");
		}
		Long expectedVersionId = checklist.getNoticeVersion().getId();
		Long actualVersionId = parsePositiveId(result.noticeVersionId(), "noticeVersionId");
		if (!expectedVersionId.equals(actualVersionId)) {
			throw new AnalysisResultValidationException("체크리스트 분석 결과의 공고 버전 ID가 일치하지 않습니다.");
		}
		if (result.checklistItems() == null || result.submissionUnits() == null) {
			throw new AnalysisResultValidationException("체크리스트 항목 또는 제출 단위 목록이 누락되었습니다.");
		}

		Set<Long> validAttachmentIds = noticeAttachmentRepository
				.findByNoticeVersion_IdOrderByIdAsc(expectedVersionId)
				.stream()
				.map(NoticeAttachment::getId)
				.collect(Collectors.toSet());

		List<ChecklistItem> items = buildChecklistItems(checklist, expectedVersionId, validAttachmentIds, result.checklistItems());
		List<SubmissionUnit> units = buildSubmissionUnits(expectedVersionId, validAttachmentIds, result.submissionUnits());

		if (!items.isEmpty()) {
			checklistItemRepository.saveAll(items);
		}
		checklist.markReady(units, now);
	}

	private List<ChecklistItem> buildChecklistItems(
			Checklist checklist,
			Long expectedVersionId,
			Set<Long> validAttachmentIds,
			List<AnalysisChecklistItem> rawItems
	) {
		List<ChecklistItem> items = new ArrayList<>(rawItems.size());
		for (int index = 0; index < rawItems.size(); index++) {
			AnalysisChecklistItem raw = rawItems.get(index);
			int expectedPosition = index + 1;
			if (raw == null) {
				throw new AnalysisResultValidationException("체크리스트 항목이 비어 있습니다.");
			}
			if (raw.position() == null || raw.position() != expectedPosition) {
				throw new AnalysisResultValidationException("체크리스트 position은 1부터 연속이어야 합니다.");
			}
			if (raw.previousItemId() != null) {
				throw new AnalysisResultValidationException("최초 체크리스트 항목에는 previousItemId를 지정할 수 없습니다.");
			}
			String title = requireNonBlank(raw.title(), "체크리스트 항목 제목");
			if (title.length() > MAX_TITLE_LENGTH) {
				throw new AnalysisResultValidationException("체크리스트 항목 제목 길이가 상한을 초과했습니다.");
			}
			List<String> requiredDocuments = validateRequiredDocuments(raw.requiredDocuments());
			List<NoticeEvidence> evidence = validateEvidence(raw.evidence(), expectedVersionId, validAttachmentIds);

			items.add(new ChecklistItem(
					checklist,
					null,
					raw.position(),
					title,
					normalizeOptional(raw.applicability()),
					requiredDocuments,
					normalizeOptional(raw.criteria()),
					raw.dueAt(),
					normalizeOptional(raw.submissionMethod()),
					evidence
			));
		}
		return items;
	}

	private List<SubmissionUnit> buildSubmissionUnits(
			Long expectedVersionId,
			Set<Long> validAttachmentIds,
			List<AnalysisSubmissionUnit> rawUnits
	) {
		List<SubmissionUnit> units = new ArrayList<>(rawUnits.size());
		Set<UnitCode> seenCodes = new HashSet<>();
		for (AnalysisSubmissionUnit raw : rawUnits) {
			if (raw == null) {
				throw new AnalysisResultValidationException("제출 단위 항목이 비어 있습니다.");
			}
			UnitCode code = parseUnitCode(raw.unitCode());
			if (!seenCodes.add(code)) {
				throw new AnalysisResultValidationException("제출 단위 코드가 중복되었습니다: " + code);
			}
			String label = requireNonBlank(raw.label(), "제출 단위 이름");
			List<NoticeEvidence> evidence = validateEvidence(raw.evidence(), expectedVersionId, validAttachmentIds);
			units.add(new SubmissionUnit(code, label, normalizeOptional(raw.applicability()), evidence));
		}
		return units;
	}

	private List<String> validateRequiredDocuments(List<String> rawDocuments) {
		if (rawDocuments == null) {
			throw new AnalysisResultValidationException("필요 서류 목록이 누락되었습니다.");
		}
		List<String> normalized = new ArrayList<>(rawDocuments.size());
		for (String name : rawDocuments) {
			normalized.add(requireNonBlank(name, "필요 서류 이름"));
		}
		return List.copyOf(normalized);
	}

	private List<NoticeEvidence> validateEvidence(
			List<AnalysisNoticeEvidence> rawEvidence,
			Long expectedVersionId,
			Set<Long> validAttachmentIds
	) {
		if (rawEvidence == null || rawEvidence.isEmpty()) {
			throw new AnalysisResultValidationException("원문 근거가 누락되었습니다.");
		}
		List<NoticeEvidence> result = new ArrayList<>(rawEvidence.size());
		for (AnalysisNoticeEvidence raw : rawEvidence) {
			if (raw == null) {
				throw new AnalysisResultValidationException("원문 근거 항목이 비어 있습니다.");
			}
			Long versionId = parsePositiveId(raw.noticeVersionId(), "evidence.noticeVersionId");
			if (!expectedVersionId.equals(versionId)) {
				throw new AnalysisResultValidationException("원문 근거의 공고 버전 ID가 일치하지 않습니다.");
			}
			Long attachmentId = null;
			if (raw.attachmentId() != null) {
				attachmentId = parsePositiveId(raw.attachmentId(), "evidence.attachmentId");
				if (!validAttachmentIds.contains(attachmentId)) {
					throw new AnalysisResultValidationException("해당 공고 버전에 존재하지 않는 첨부 ID입니다: " + attachmentId);
				}
			}
			String location = requireNonBlank(raw.location(), "근거 위치");
			String excerpt = requireNonBlank(raw.excerpt(), "근거 발췌문");
			result.add(new NoticeEvidence(versionId, attachmentId, location, excerpt));
		}
		return List.copyOf(result);
	}

	private static UnitCode parseUnitCode(String rawCode) {
		if (rawCode == null || rawCode.isBlank()) {
			throw new AnalysisResultValidationException("제출 단위 코드가 비어 있습니다.");
		}
		try {
			return UnitCode.valueOf(rawCode.strip());
		} catch (IllegalArgumentException exception) {
			throw new AnalysisResultValidationException("허용되지 않은 제출 단위 코드입니다: " + rawCode);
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
}
