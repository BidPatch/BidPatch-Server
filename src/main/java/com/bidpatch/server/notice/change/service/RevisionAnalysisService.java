package com.bidpatch.server.notice.change.service;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.dto.AnalysisChecklistItem;
import com.bidpatch.server.analysis.dto.AnalysisNoticeEvidence;
import com.bidpatch.server.analysis.dto.AnalysisRevisionChange;
import com.bidpatch.server.analysis.dto.AnalysisSubmissionUnit;
import com.bidpatch.server.analysis.dto.RevisionAnalysisResult;
import com.bidpatch.server.analysis.exception.AnalysisResultValidationException;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.notice.change.domain.ChangeItem;
import com.bidpatch.server.notice.change.domain.ChecklistItemIds;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RevisionAnalysisService {

	public static final Duration ATTEMPT_TIMEOUT = Duration.ofMinutes(15);
	private static final int MAX_TITLE_LENGTH = 500;

	private final NoticeChangeRepository noticeChangeRepository;
	private final ChecklistRepository checklistRepository;
	private final ChecklistItemRepository checklistItemRepository;
	private final NoticeAttachmentRepository noticeAttachmentRepository;
	private final AnalysisAttemptRepository analysisAttemptRepository;

	@Transactional(propagation = Propagation.MANDATORY)
	public void enqueueRevision(NoticeVersion fromVersion, NoticeVersion toVersion, Instant now) {
		if (fromVersion == null || toVersion == null) {
			return;
		}
		if (!fromVersion.getNotice().getId().equals(toVersion.getNotice().getId())
				|| toVersion.getVersionNumber() != fromVersion.getVersionNumber() + 1) {
			throw new IllegalArgumentException("정정 분석은 같은 공고의 연속된 두 버전에 대해서만 예약할 수 있습니다.");
		}
		if (noticeChangeRepository.findByToVersion_Id(toVersion.getId()).isPresent()) {
			return;
		}
		if (checklistRepository.findByNoticeVersion_Id(toVersion.getId()).isEmpty()) {
			checklistRepository.save(Checklist.queued(toVersion, now));
		}
		NoticeChange savedChange = noticeChangeRepository.save(NoticeChange.queued(fromVersion, toVersion, now));
		AnalysisAttempt attempt = AnalysisAttempt.queuedForRevision(
				savedChange.getId(),
				toVersion.getId(),
				1,
				now,
				now,
				now.plus(ATTEMPT_TIMEOUT)
		);
		analysisAttemptRepository.save(attempt);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void applyRevisionResult(
			NoticeChange noticeChange,
			Checklist targetChecklist,
			RevisionAnalysisResult result,
			Instant now
	) {
		if (noticeChange.getComparisonStatus() == NoticeChange.ComparisonStatus.READY
				&& targetChecklist.getStatus() == Checklist.Status.READY) {
			return;
		}
		if (result == null) {
			throw new AnalysisResultValidationException("정정 비교 분석 결과가 비어 있습니다.");
		}

		Long expectedFromVersionId = noticeChange.getFromVersion().getId();
		Long expectedToVersionId = noticeChange.getToVersion().getId();
		Long actualFromVersionId = parsePositiveId(result.fromVersionId(), "fromVersionId");
		Long actualToVersionId = parsePositiveId(result.toVersionId(), "toVersionId");
		if (!expectedFromVersionId.equals(actualFromVersionId) || !expectedToVersionId.equals(actualToVersionId)) {
			throw new AnalysisResultValidationException("정정 비교 분석 결과의 공고 버전 ID가 일치하지 않습니다.");
		}
		if (result.changes() == null || result.checklistItems() == null || result.submissionUnits() == null) {
			throw new AnalysisResultValidationException("정정 변경 내역, 체크리스트 항목 또는 제출 단위가 누락되었습니다.");
		}

		Set<Long> fromAttachments = attachmentIds(expectedFromVersionId);
		Set<Long> toAttachments = attachmentIds(expectedToVersionId);
		Map<Long, ChecklistItem> previousItemsById = loadPreviousReadyItems(expectedFromVersionId);

		List<ChecklistItem> builtChecklistItems = buildChecklistItems(
				targetChecklist,
				expectedFromVersionId,
				expectedToVersionId,
				fromAttachments,
				toAttachments,
				previousItemsById,
				result.checklistItems()
		);
		Map<Integer, ChecklistItem> draftItemsByPosition = new HashMap<>(builtChecklistItems.size());
		for (ChecklistItem item : builtChecklistItems) {
			draftItemsByPosition.put(item.getPosition(), item);
		}

		List<SubmissionUnit> builtSubmissionUnits = buildSubmissionUnits(
				expectedFromVersionId,
				expectedToVersionId,
				fromAttachments,
				toAttachments,
				result.submissionUnits()
		);

		List<ValidatedChangeDraft> validatedChanges = validateChanges(
				result.changes(),
				expectedFromVersionId,
				expectedToVersionId,
				fromAttachments,
				toAttachments,
				previousItemsById,
				draftItemsByPosition
		);

		List<ChecklistItem> persistedItems;
		if (checklistItemRepository.existsByChecklist_Id(targetChecklist.getId())) {
			persistedItems = checklistItemRepository.findByChecklist_IdOrderByPositionAsc(targetChecklist.getId());
		} else if (builtChecklistItems.isEmpty()) {
			persistedItems = List.of();
		} else {
			persistedItems = checklistItemRepository.saveAllAndFlush(builtChecklistItems);
		}

		Map<Integer, Long> savedItemIdByPosition = new HashMap<>(persistedItems.size());
		for (ChecklistItem saved : persistedItems) {
			savedItemIdByPosition.put(saved.getPosition(), saved.getId());
		}

		List<ChangeItem> changeItems = new ArrayList<>(validatedChanges.size());
		for (ValidatedChangeDraft draft : validatedChanges) {
			List<Long> afterIds = new ArrayList<>(draft.newItemPositions().size());
			for (Integer position : draft.newItemPositions()) {
				Long savedId = savedItemIdByPosition.get(position);
				if (savedId == null) {
					throw new AnalysisResultValidationException(
							"저장된 체크리스트에서 변경 내역의 항목 순번을 찾을 수 없습니다: " + position);
				}
				afterIds.add(savedId);
			}
			changeItems.add(new ChangeItem(
					draft.category(),
					draft.kind(),
					draft.summary(),
					new ChecklistItemIds(draft.previousItemIds(), List.copyOf(afterIds)),
					draft.beforeEvidence(),
					draft.afterEvidence()
			));
		}

		targetChecklist.markReady(builtSubmissionUnits, now);
		noticeChange.markReady(changeItems);
	}

	private Set<Long> attachmentIds(Long noticeVersionId) {
		return noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(noticeVersionId)
				.stream()
				.map(NoticeAttachment::getId)
				.collect(Collectors.toSet());
	}

	private Map<Long, ChecklistItem> loadPreviousReadyItems(Long fromVersionId) {
		Map<Long, ChecklistItem> itemsById = new LinkedHashMap<>();
		checklistRepository.findByNoticeVersion_Id(fromVersionId)
				.filter(checklist -> checklist.getStatus() == Checklist.Status.READY)
				.ifPresent(checklist -> {
					for (ChecklistItem item : checklistItemRepository.findByChecklist_IdOrderByPositionAsc(checklist.getId())) {
						itemsById.put(item.getId(), item);
					}
				});
		return itemsById;
	}

	private List<ChecklistItem> buildChecklistItems(
			Checklist targetChecklist,
			Long fromVersionId,
			Long toVersionId,
			Set<Long> fromAttachments,
			Set<Long> toAttachments,
			Map<Long, ChecklistItem> previousItemsById,
			List<AnalysisChecklistItem> rawItems
	) {
		List<ChecklistItem> items = new ArrayList<>(rawItems.size());
		Set<Long> usedPreviousIds = new HashSet<>();
		for (int index = 0; index < rawItems.size(); index++) {
			AnalysisChecklistItem raw = rawItems.get(index);
			int expectedPosition = index + 1;
			if (raw == null) {
				throw new AnalysisResultValidationException("체크리스트 항목이 비어 있습니다.");
			}
			if (raw.position() == null || raw.position() != expectedPosition) {
				throw new AnalysisResultValidationException("체크리스트 position은 1부터 연속이어야 합니다.");
			}

			ChecklistItem previousItem = null;
			if (raw.previousItemId() != null) {
				Long previousId = parsePositiveId(raw.previousItemId(), "checklistItems.previousItemId");
				previousItem = previousItemsById.get(previousId);
				if (previousItem == null) {
					throw new AnalysisResultValidationException(
							"이전 체크리스트에 존재하지 않는 previousItemId입니다: " + previousId);
				}
				if (!usedPreviousIds.add(previousId)) {
					throw new AnalysisResultValidationException(
							"previousItemId는 새 체크리스트 항목에 한 번만 연결할 수 있습니다: " + previousId);
				}
			}

			String title = requireNonBlank(raw.title(), "체크리스트 항목 제목");
			if (title.length() > MAX_TITLE_LENGTH) {
				throw new AnalysisResultValidationException("체크리스트 항목 제목 길이가 상한을 초과했습니다.");
			}
			List<String> requiredDocuments = validateRequiredDocuments(raw.requiredDocuments());
			List<NoticeEvidence> evidence = validateChecklistEvidence(
					raw.evidence(),
					fromVersionId,
					toVersionId,
					fromAttachments,
					toAttachments,
					previousItem
			);

			items.add(new ChecklistItem(
					targetChecklist,
					previousItem,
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
			Long fromVersionId,
			Long toVersionId,
			Set<Long> fromAttachments,
			Set<Long> toAttachments,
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
			List<NoticeEvidence> evidence = validateEvidenceForVersions(
					raw.evidence(),
					fromVersionId,
					toVersionId,
					fromAttachments,
					toAttachments,
					false
			);
			units.add(new SubmissionUnit(code, label, normalizeOptional(raw.applicability()), evidence));
		}
		return units;
	}

	private List<ValidatedChangeDraft> validateChanges(
			List<AnalysisRevisionChange> rawChanges,
			Long fromVersionId,
			Long toVersionId,
			Set<Long> fromAttachments,
			Set<Long> toAttachments,
			Map<Long, ChecklistItem> previousItemsById,
			Map<Integer, ChecklistItem> draftItemsByPosition
	) {
		List<ValidatedChangeDraft> drafts = new ArrayList<>(rawChanges.size());
		for (AnalysisRevisionChange raw : rawChanges) {
			if (raw == null) {
				throw new AnalysisResultValidationException("정정 변경 항목이 비어 있습니다.");
			}
			ChangeItem.Category category = parseCategory(raw.category());
			ChangeItem.Kind kind = parseKind(raw.kind());
			String summary = requireNonBlank(raw.summary(), "정정 변경 요약");

			if (raw.previousItemIds() == null || raw.newItemPositions() == null) {
				throw new AnalysisResultValidationException("정정 변경의 체크리스트 참조 배열이 누락되었습니다.");
			}
			List<Long> previousIds = new ArrayList<>(raw.previousItemIds().size());
			Set<Long> seenPreviousIds = new HashSet<>();
			for (String rawPreviousId : raw.previousItemIds()) {
				Long parsedId = parsePositiveId(rawPreviousId, "changes.previousItemIds");
				if (!previousItemsById.containsKey(parsedId)) {
					throw new AnalysisResultValidationException(
							"변경 내역에 존재하지 않는 이전 체크리스트 항목 ID가 있습니다: " + parsedId);
				}
				if (!seenPreviousIds.add(parsedId)) {
					throw new AnalysisResultValidationException(
							"변경 내역의 previousItemIds에 중복 ID가 있습니다: " + parsedId);
				}
				previousIds.add(parsedId);
			}

			List<Integer> newPositions = new ArrayList<>(raw.newItemPositions().size());
			Set<Integer> seenPositions = new HashSet<>();
			for (Integer position : raw.newItemPositions()) {
				if (position == null || !draftItemsByPosition.containsKey(position)) {
					throw new AnalysisResultValidationException(
							"변경 내역의 newItemPositions가 유효한 체크리스트 순번이 아닙니다: " + position);
				}
				if (!seenPositions.add(position)) {
					throw new AnalysisResultValidationException(
							"변경 내역의 newItemPositions에 중복 순번이 있습니다: " + position);
				}
				newPositions.add(position);
			}

			if (kind == ChangeItem.Kind.ADDED && !previousIds.isEmpty()) {
				throw new AnalysisResultValidationException("ADDED 변경에는 previousItemIds를 지정할 수 없습니다.");
			}
			if (kind == ChangeItem.Kind.REMOVED && !newPositions.isEmpty()) {
				throw new AnalysisResultValidationException("REMOVED 변경에는 newItemPositions를 지정할 수 없습니다.");
			}
			if (kind == ChangeItem.Kind.UPDATED && !previousIds.isEmpty()) {
				for (Integer position : newPositions) {
					ChecklistItem linkedItem = draftItemsByPosition.get(position);
					if (linkedItem.getPreviousItem() != null
							&& !seenPreviousIds.contains(linkedItem.getPreviousItem().getId())) {
						throw new AnalysisResultValidationException(
								"변경 내역과 새 체크리스트 항목의 이전 요건 ID가 일치하지 않습니다.");
					}
				}
			}

			List<NoticeEvidence> afterEvidence = validateEvidenceForVersions(
					raw.afterEvidence(),
					null,
					toVersionId,
					Set.of(),
					toAttachments,
					false
			);
			List<NoticeEvidence> beforeEvidence = validateBeforeEvidence(
					raw.beforeEvidence(),
					kind,
					fromVersionId,
					fromAttachments,
					previousIds,
					previousItemsById
			);
			if (kind == ChangeItem.Kind.UPDATED && beforeEvidence.isEmpty()) {
				throw new AnalysisResultValidationException("UPDATED 변경에는 변경 전 원문 근거가 필요합니다.");
			}

			drafts.add(new ValidatedChangeDraft(
					category,
					kind,
					summary,
					List.copyOf(previousIds),
					List.copyOf(newPositions),
					beforeEvidence,
					afterEvidence
			));
		}
		return drafts;
	}

	private List<NoticeEvidence> validateChecklistEvidence(
			List<AnalysisNoticeEvidence> rawEvidence,
			Long fromVersionId,
			Long toVersionId,
			Set<Long> fromAttachments,
			Set<Long> toAttachments,
			ChecklistItem previousItem
	) {
		if (rawEvidence == null || rawEvidence.isEmpty()) {
			throw new AnalysisResultValidationException("체크리스트 항목의 원문 근거가 누락되었습니다.");
		}
		Set<NoticeEvidence> allowedCarriedEvidence = previousItem != null && previousItem.getEvidence() != null
				? new HashSet<>(previousItem.getEvidence())
				: Set.of();

		List<NoticeEvidence> result = new ArrayList<>(rawEvidence.size());
		for (AnalysisNoticeEvidence raw : rawEvidence) {
			NoticeEvidence parsed = parseEvidence(raw);
			if (isValidForVersion(parsed, toVersionId, toAttachments)
					|| isValidForVersion(parsed, fromVersionId, fromAttachments)
					|| allowedCarriedEvidence.contains(parsed)) {
				result.add(parsed);
				continue;
			}
			throw new AnalysisResultValidationException(
					"체크리스트 항목의 원문 근거 버전 또는 첨부 ID가 올바르지 않습니다.");
		}
		return List.copyOf(result);
	}

	private List<NoticeEvidence> validateBeforeEvidence(
			List<AnalysisNoticeEvidence> rawEvidence,
			ChangeItem.Kind kind,
			Long fromVersionId,
			Set<Long> fromAttachments,
			List<Long> previousIds,
			Map<Long, ChecklistItem> previousItemsById
	) {
		if (rawEvidence == null) {
			throw new AnalysisResultValidationException("변경 전 원문 근거 배열이 누락되었습니다.");
		}
		Set<NoticeEvidence> allowedStoredEvidence = new HashSet<>();
		if (kind == ChangeItem.Kind.UPDATED || kind == ChangeItem.Kind.REMOVED) {
			for (Long previousId : previousIds) {
				ChecklistItem previousItem = previousItemsById.get(previousId);
				if (previousItem != null && previousItem.getEvidence() != null) {
					allowedStoredEvidence.addAll(previousItem.getEvidence());
				}
			}
		}

		List<NoticeEvidence> result = new ArrayList<>(rawEvidence.size());
		for (AnalysisNoticeEvidence raw : rawEvidence) {
			NoticeEvidence parsed = parseEvidence(raw);
			if (isValidForVersion(parsed, fromVersionId, fromAttachments)
					|| allowedStoredEvidence.contains(parsed)) {
				result.add(parsed);
				continue;
			}
			throw new AnalysisResultValidationException(
					"변경 전 원문 근거는 직전 공고 버전 또는 연결된 이전 요건의 근거여야 합니다.");
		}
		return List.copyOf(result);
	}

	private List<NoticeEvidence> validateEvidenceForVersions(
			List<AnalysisNoticeEvidence> rawEvidence,
			Long optionalFromVersionId,
			Long toVersionId,
			Set<Long> fromAttachments,
			Set<Long> toAttachments,
			boolean allowEmpty
	) {
		if (rawEvidence == null || (!allowEmpty && rawEvidence.isEmpty())) {
			throw new AnalysisResultValidationException("원문 근거가 누락되었습니다.");
		}
		List<NoticeEvidence> result = new ArrayList<>(rawEvidence.size());
		for (AnalysisNoticeEvidence raw : rawEvidence) {
			NoticeEvidence parsed = parseEvidence(raw);
			boolean matchesTo = isValidForVersion(parsed, toVersionId, toAttachments);
			boolean matchesFrom = optionalFromVersionId != null
					&& isValidForVersion(parsed, optionalFromVersionId, fromAttachments);
			if (!matchesTo && !matchesFrom) {
				throw new AnalysisResultValidationException("원문 근거의 공고 버전 ID 또는 첨부 ID가 올바르지 않습니다.");
			}
			result.add(parsed);
		}
		return List.copyOf(result);
	}

	private static boolean isValidForVersion(
			NoticeEvidence evidence,
			Long expectedVersionId,
			Set<Long> validAttachmentIds
	) {
		if (!expectedVersionId.equals(evidence.noticeVersionId())) {
			return false;
		}
		return evidence.attachmentId() == null || validAttachmentIds.contains(evidence.attachmentId());
	}

	private static NoticeEvidence parseEvidence(AnalysisNoticeEvidence raw) {
		if (raw == null) {
			throw new AnalysisResultValidationException("원문 근거 항목이 비어 있습니다.");
		}
		Long versionId = parsePositiveId(raw.noticeVersionId(), "evidence.noticeVersionId");
		Long attachmentId = raw.attachmentId() == null
				? null
				: parsePositiveId(raw.attachmentId(), "evidence.attachmentId");
		String location = requireNonBlank(raw.location(), "근거 위치");
		String excerpt = requireNonBlank(raw.excerpt(), "근거 발췌문");
		return new NoticeEvidence(versionId, attachmentId, location, excerpt);
	}

	private static List<String> validateRequiredDocuments(List<String> rawDocuments) {
		if (rawDocuments == null) {
			throw new AnalysisResultValidationException("필요 서류 목록이 누락되었습니다.");
		}
		List<String> normalized = new ArrayList<>(rawDocuments.size());
		for (String name : rawDocuments) {
			normalized.add(requireNonBlank(name, "필요 서류 이름"));
		}
		return List.copyOf(normalized);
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

	private static ChangeItem.Category parseCategory(String rawCategory) {
		if (rawCategory == null || rawCategory.isBlank()) {
			throw new AnalysisResultValidationException("정정 변경 분류가 비어 있습니다.");
		}
		try {
			return ChangeItem.Category.valueOf(rawCategory.strip());
		} catch (IllegalArgumentException exception) {
			throw new AnalysisResultValidationException("허용되지 않은 정정 변경 분류입니다: " + rawCategory);
		}
	}

	private static ChangeItem.Kind parseKind(String rawKind) {
		if (rawKind == null || rawKind.isBlank()) {
			throw new AnalysisResultValidationException("정정 변경 유형이 비어 있습니다.");
		}
		try {
			return ChangeItem.Kind.valueOf(rawKind.strip());
		} catch (IllegalArgumentException exception) {
			throw new AnalysisResultValidationException("허용되지 않은 정정 변경 유형입니다: " + rawKind);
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

	private record ValidatedChangeDraft(
			ChangeItem.Category category,
			ChangeItem.Kind kind,
			String summary,
			List<Long> previousItemIds,
			List<Integer> newItemPositions,
			List<NoticeEvidence> beforeEvidence,
			List<NoticeEvidence> afterEvidence
	) {
	}
}
