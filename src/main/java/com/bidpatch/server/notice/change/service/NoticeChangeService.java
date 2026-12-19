package com.bidpatch.server.notice.change.service;

import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.dto.NoticeChangePageResponse;
import com.bidpatch.server.notice.change.dto.NoticeChangeResponse;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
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
public class NoticeChangeService {

	public static final int DEFAULT_PAGE_SIZE = 20;
	public static final int MAX_PAGE_SIZE = 100;

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final NoticeChangeRepository noticeChangeRepository;

	public NoticeChangePageResponse getChanges(
			Long userId,
			Long trackedNoticeId,
			Long toVersionId,
			Integer limit,
			Long cursor
	) {
		if (trackedNoticeId == null || trackedNoticeId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "trackedNoticeId 값이 올바르지 않습니다.");
		}
		if (toVersionId != null && toVersionId <= 0) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "toVersionId 값이 올바르지 않습니다.");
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

		if (toVersionId != null) {
			noticeVersionRepository.findByIdAndNotice_Id(toVersionId, notice.getId())
					.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND));
			Optional<NoticeChange> change = noticeChangeRepository
					.findByNoticeIdAndToVersionId(notice.getId(), toVersionId);
			if (change.isEmpty() || (cursor != null && change.get().getId() >= cursor)) {
				return new NoticeChangePageResponse(List.of(), null);
			}
			return new NoticeChangePageResponse(List.of(NoticeChangeResponse.from(change.get())), null);
		}

		Pageable pageable = PageRequest.of(0, pageSize + 1);
		List<NoticeChange> rows = noticeChangeRepository.findPageByNoticeId(notice.getId(), cursor, pageable);
		boolean hasMore = rows.size() > pageSize;
		List<NoticeChange> page = hasMore ? rows.subList(0, pageSize) : rows;
		String nextCursor = hasMore ? page.getLast().getId().toString() : null;
		List<NoticeChangeResponse> items = page.stream()
				.map(NoticeChangeResponse::from)
				.toList();
		return new NoticeChangePageResponse(items, nextCursor);
	}
}
