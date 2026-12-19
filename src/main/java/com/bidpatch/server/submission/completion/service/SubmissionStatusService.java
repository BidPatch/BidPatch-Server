package com.bidpatch.server.submission.completion.service;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import com.bidpatch.server.submission.completion.dto.SubmissionStatusItemResponse;
import com.bidpatch.server.submission.completion.dto.SubmissionStatusesResponse;
import com.bidpatch.server.submission.completion.dto.UpdateSubmissionStatusRequest;
import com.bidpatch.server.submission.completion.dto.UpdateSubmissionStatusResponse;
import com.bidpatch.server.submission.completion.repository.SubmissionMarkRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.OwnedTrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SubmissionStatusService {

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeRepository noticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final ChecklistRepository checklistRepository;
	private final SubmissionMarkRepository submissionMarkRepository;
	private final Clock clock;

	@Autowired
	public SubmissionStatusService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeRepository noticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			ChecklistRepository checklistRepository,
			SubmissionMarkRepository submissionMarkRepository
	) {
		this(
				trackedNoticeRepository,
				noticeRepository,
				noticeVersionRepository,
				checklistRepository,
				submissionMarkRepository,
				Clock.systemUTC()
		);
	}

	SubmissionStatusService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeRepository noticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			ChecklistRepository checklistRepository,
			SubmissionMarkRepository submissionMarkRepository,
			Clock clock
	) {
		this.trackedNoticeRepository = trackedNoticeRepository;
		this.noticeRepository = noticeRepository;
		this.noticeVersionRepository = noticeVersionRepository;
		this.checklistRepository = checklistRepository;
		this.submissionMarkRepository = submissionMarkRepository;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public SubmissionStatusesResponse getSubmissionStatuses(
			Long userId,
			Long trackedNoticeId,
			Long noticeVersionId
	) {
		if (trackedNoticeId == null || trackedNoticeId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "trackedNoticeId 값이 올바르지 않습니다.");
		}
		if (noticeVersionId != null && noticeVersionId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "noticeVersionId 값이 올바르지 않습니다.");
		}

		OwnedTrackedNotice owned = trackedNoticeRepository.findOwnedActiveById(userId, trackedNoticeId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		Notice notice = owned.notice();

		NoticeVersion targetVersion;
		if (noticeVersionId != null) {
			targetVersion = noticeVersionRepository.findByIdAndNotice_Id(noticeVersionId, notice.getId())
					.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		} else {
			Optional<NoticeVersion> latest = noticeVersionRepository
					.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId());
			if (latest.isEmpty()) {
				return new SubmissionStatusesResponse(null, null, null, List.of());
			}
			targetVersion = latest.get();
		}

		String versionId = targetVersion.getId().toString();
		String officialRevision = normalizeOfficialRevision(targetVersion.getOfficialRevision());
		Optional<Checklist> checklistOpt = checklistRepository.findByNoticeVersion_Id(targetVersion.getId());
		Checklist.Status checklistStatus = checklistOpt.map(Checklist::getStatus).orElse(Checklist.Status.QUEUED);

		if (officialRevision == null || checklistStatus != Checklist.Status.READY) {
			return new SubmissionStatusesResponse(versionId, officialRevision, checklistStatus, List.of());
		}

		List<SubmissionUnit> units = checklistOpt.get().getSubmissionUnits();
		if (units == null || units.isEmpty()) {
			return new SubmissionStatusesResponse(versionId, officialRevision, checklistStatus, List.of());
		}

		List<SubmissionMark> marks = submissionMarkRepository
				.findByIdTrackedNoticeIdAndIdOfficialRevision(trackedNoticeId, officialRevision);
		Map<String, SubmissionMark> marksByUnitCode = new HashMap<>(marks.size());
		for (SubmissionMark mark : marks) {
			marksByUnitCode.put(mark.getId().unitCode(), mark);
		}

		List<SubmissionStatusItemResponse> items = new ArrayList<>(units.size());
		for (SubmissionUnit unit : units) {
			if (unit == null || unit.unitCode() == null) {
				continue;
			}
			SubmissionMark mark = marksByUnitCode.get(unit.unitCode().name());
			items.add(SubmissionStatusItemResponse.from(unit, mark));
		}

		return new SubmissionStatusesResponse(versionId, officialRevision, checklistStatus, List.copyOf(items));
	}

	@Transactional
	public UpdateSubmissionStatusResponse updateSubmissionStatus(
			Long userId,
			Long trackedNoticeId,
			String unitCode,
			String rawNoticeVersionId,
			Boolean markedSubmitted
	) {
		return updateSubmissionStatus(userId, trackedNoticeId, unitCode, rawNoticeVersionId, markedSubmitted, false);
	}

	@Transactional
	public UpdateSubmissionStatusResponse updateSubmissionStatus(
			Long userId,
			Long trackedNoticeId,
			String unitCode,
			String rawNoticeVersionId,
			Boolean markedSubmitted,
			boolean requireLatest
	) {
		if (trackedNoticeId == null || trackedNoticeId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "trackedNoticeId 값이 올바르지 않습니다.");
		}
		if (unitCode == null || unitCode.isBlank()) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "unitCode 값이 올바르지 않습니다.");
		}
		if (markedSubmitted == null) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "markedSubmitted 값이 필요합니다.");
		}
		Long noticeVersionId = parsePositiveId(rawNoticeVersionId);

		TrackedNotice trackedNotice = trackedNoticeRepository
				.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(trackedNoticeId, userId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));

		Long noticeId = trackedNotice.getNoticeId();
		if (requireLatest) {
			// 수집기와 정정 감시기가 새 버전을 저장할 때 잠그는 공고 행이다.
			// 일반 조회로 읽기 스냅샷을 만들기 전에 잠그고 표시 저장까지 유지한다.
			noticeRepository.findByIdForUpdate(noticeId)
					.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		}
		NoticeVersion targetVersion = noticeVersionRepository.findByIdAndNotice_Id(noticeVersionId, noticeId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		if (requireLatest) {
			NoticeVersion latest = noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(noticeId)
					.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
			if (!noticeVersionId.equals(latest.getId())) {
				throw new ApplicationException(ErrorCode.SUBMISSION_CHANGED);
			}
		}

		String officialRevision = normalizeOfficialRevision(targetVersion.getOfficialRevision());
		if (officialRevision == null) {
			throw new ApplicationException(ErrorCode.OFFICIAL_REVISION_REQUIRED);
		}

		Checklist checklist = checklistRepository.findByNoticeVersion_Id(targetVersion.getId())
				.filter(found -> found.getStatus() == Checklist.Status.READY)
				.orElseThrow(() -> new ApplicationException(ErrorCode.CHECKLIST_NOT_READY,
						"체크리스트가 준비된 후에 제출 완료를 표시할 수 있습니다."));

		List<SubmissionUnit> units = checklist.getSubmissionUnits() != null
				? checklist.getSubmissionUnits()
				: List.of();
		SubmissionUnit matchedUnit = null;
		for (SubmissionUnit unit : units) {
			if (unit != null && unit.unitCode() != null && unit.unitCode().name().equals(unitCode)) {
				matchedUnit = unit;
				break;
			}
		}
		if (matchedUnit == null) {
			throw new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND);
		}

		SubmissionMarkId markId = new SubmissionMarkId(
				trackedNoticeId,
				officialRevision,
				matchedUnit.unitCode().name()
		);
		SubmissionMark resultMark;
		if (Boolean.TRUE.equals(markedSubmitted)) {
			Optional<SubmissionMark> existing = submissionMarkRepository.findById(markId);
			if (existing.isPresent()) {
				resultMark = existing.get();
			} else {
				Instant markedAt = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
				resultMark = submissionMarkRepository.save(new SubmissionMark(markId, markedAt));
			}
		} else {
			submissionMarkRepository.findById(markId).ifPresent(submissionMarkRepository::delete);
			resultMark = null;
		}

		return new UpdateSubmissionStatusResponse(
				targetVersion.getId().toString(),
				officialRevision,
				SubmissionStatusItemResponse.from(matchedUnit, resultMark)
		);
	}

	private static String normalizeOfficialRevision(String officialRevision) {
		if (officialRevision == null || officialRevision.isBlank()) {
			return null;
		}
		return officialRevision;
	}

	private static Long parsePositiveId(String rawNoticeVersionId) {
		if (rawNoticeVersionId == null
				|| !rawNoticeVersionId.matches(UpdateSubmissionStatusRequest.POSITIVE_ID_PATTERN)) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "noticeVersionId 값이 올바르지 않습니다.");
		}
		try {
			long parsed = Long.parseLong(rawNoticeVersionId);
			if (parsed <= 0) {
				throw new ApplicationException(ErrorCode.INVALID_REQUEST, "noticeVersionId 값이 올바르지 않습니다.");
			}
			return parsed;
		} catch (NumberFormatException exception) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "noticeVersionId 값이 올바르지 않습니다.");
		}
	}
}
