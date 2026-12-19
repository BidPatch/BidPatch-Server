package com.bidpatch.server.notice.checklist.service;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.dto.ChecklistItemResponse;
import com.bidpatch.server.notice.checklist.dto.ChecklistResponse;
import com.bidpatch.server.notice.checklist.dto.ChecklistSummaryResponse;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.tracking.repository.OwnedTrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ChecklistService {

	private static final FailureDetails COLLECTION_FAILED_FALLBACK = new FailureDetails(
			"NOTICE_COLLECTION_FAILED",
			"공고 원문을 수집하지 못해 체크리스트를 생성할 수 없습니다.",
			true
	);

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final ChecklistRepository checklistRepository;
	private final ChecklistItemRepository checklistItemRepository;

	public ChecklistResponse getChecklist(Long userId, Long trackedNoticeId, Long noticeVersionId) {
		if (trackedNoticeId == null || trackedNoticeId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "trackedNoticeId 값이 올바르지 않습니다.");
		}
		if (noticeVersionId != null && noticeVersionId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "noticeVersionId 값이 올바르지 않습니다.");
		}

		OwnedTrackedNotice owned = trackedNoticeRepository.findOwnedActiveById(userId, trackedNoticeId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
		Notice notice = owned.notice();

		if (noticeVersionId != null) {
			NoticeVersion requested = noticeVersionRepository.findByIdAndNotice_Id(noticeVersionId, notice.getId())
					.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
			return toResponse(requested);
		}

		Optional<NoticeVersion> latest = noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId());
		if (latest.isEmpty()) {
			if (notice.getCollectionStatus() == Notice.CollectionStatus.FAILED) {
				FailureDetails failure = notice.getCollectionFailure() != null
						? notice.getCollectionFailure()
						: COLLECTION_FAILED_FALLBACK;
				return new ChecklistResponse(null, Checklist.Status.FAILED, null, failure);
			}
			return new ChecklistResponse(null, Checklist.Status.QUEUED, null, null);
		}
		return toResponse(latest.get());
	}

	private ChecklistResponse toResponse(NoticeVersion version) {
		String versionId = version.getId().toString();
		Optional<Checklist> found = checklistRepository.findByNoticeVersion_Id(version.getId());
		if (found.isEmpty()) {
			return new ChecklistResponse(versionId, Checklist.Status.QUEUED, null, null);
		}

		Checklist checklist = found.get();
		if (checklist.getStatus() == Checklist.Status.READY) {
			List<ChecklistItem> items = checklistItemRepository.findByChecklist_IdOrderByPositionAsc(checklist.getId());
			List<ChecklistItemResponse> itemResponses = items.stream()
					.map(ChecklistItemResponse::from)
					.toList();
			ChecklistSummaryResponse summary = new ChecklistSummaryResponse(
					checklist.getId().toString(),
					versionId,
					itemResponses
			);
			return new ChecklistResponse(versionId, Checklist.Status.READY, summary, null);
		}
		if (checklist.getStatus() == Checklist.Status.FAILED) {
			return new ChecklistResponse(versionId, Checklist.Status.FAILED, null, checklist.getFailure());
		}
		return new ChecklistResponse(versionId, checklist.getStatus(), null, null);
	}
}
