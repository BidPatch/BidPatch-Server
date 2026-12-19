package com.bidpatch.server.tracking.service;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.dto.NoticeAttachmentResponse;
import com.bidpatch.server.tracking.dto.NoticeVersionPageResponse;
import com.bidpatch.server.tracking.dto.NoticeVersionResponse;
import com.bidpatch.server.tracking.dto.TrackedNoticePageResponse;
import com.bidpatch.server.tracking.dto.TrackedNoticeResponse;
import com.bidpatch.server.tracking.repository.OwnedTrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class TrackedNoticeService {

	static final int PAGE_SIZE = 50;

	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final NoticeAttachmentRepository noticeAttachmentRepository;
	private final Path storageRoot;

	@Autowired
	public TrackedNoticeService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			NoticeAttachmentRepository noticeAttachmentRepository,
			@Value("${BIDPATCH_STORAGE_ROOT:./storage}") String storageRoot
	) {
		this(trackedNoticeRepository, noticeVersionRepository, noticeAttachmentRepository, Path.of(storageRoot));
	}

	public TrackedNoticeService(
			TrackedNoticeRepository trackedNoticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			NoticeAttachmentRepository noticeAttachmentRepository,
			Path storageRoot
	) {
		this.trackedNoticeRepository = trackedNoticeRepository;
		this.noticeVersionRepository = noticeVersionRepository;
		this.noticeAttachmentRepository = noticeAttachmentRepository;
		this.storageRoot = storageRoot.toAbsolutePath().normalize();
	}

	public TrackedNoticePageResponse getTrackedNotices(Long userId, Notice.Status status, Long cursor) {
		Pageable pageRequest = PageRequest.of(0, PAGE_SIZE + 1);
		List<OwnedTrackedNotice> results = trackedNoticeRepository.findOwnedActive(userId, status, cursor, pageRequest);
		List<OwnedTrackedNotice> rows = results.stream().limit(PAGE_SIZE).toList();
		List<TrackedNoticeResponse> items = rows.stream()
				.map(row -> toTrackedNoticeResponse(row, false))
				.toList();
		String nextCursor = results.size() > PAGE_SIZE ? rows.getLast().trackedNotice().getId().toString() : null;
		return new TrackedNoticePageResponse(items, nextCursor);
	}

	public Optional<TrackedNoticeResponse> getTrackedNotice(Long userId, Long trackedNoticeId) {
		return trackedNoticeRepository.findOwnedActiveById(userId, trackedNoticeId)
				.map(row -> toTrackedNoticeResponse(row, true));
	}

	@Transactional
	public void untrackTrackedNotice(Long userId, Long trackedNoticeId) {
		TrackedNotice trackedNotice = trackedNoticeRepository.findByIdAndUserIdForUpdate(trackedNoticeId, userId)
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND, "추적 공고를 찾을 수 없습니다."));
		trackedNotice.untrack(Instant.now());
	}

	public Optional<NoticeVersionPageResponse> getNoticeVersions(Long userId, Long trackedNoticeId, Integer cursor) {
		Optional<OwnedTrackedNotice> owned = trackedNoticeRepository.findOwnedActiveById(userId, trackedNoticeId);
		if (owned.isEmpty()) {
			return Optional.empty();
		}
		Long noticeId = owned.get().notice().getId();
		Pageable pageRequest = PageRequest.of(0, PAGE_SIZE + 1);
		List<NoticeVersion> results = cursor == null
				? noticeVersionRepository.findByNotice_IdOrderByVersionNumberDesc(noticeId, pageRequest)
				: noticeVersionRepository.findByNotice_IdAndVersionNumberLessThanOrderByVersionNumberDesc(
						noticeId, cursor, pageRequest);
		List<NoticeVersionResponse> items = results.stream()
				.limit(PAGE_SIZE)
				.map(version -> toVersionResponse(version, true))
				.toList();
		String nextCursor = results.size() > PAGE_SIZE ? Integer.toString(items.getLast().versionNumber()) : null;
		return Optional.of(new NoticeVersionPageResponse(items, nextCursor));
	}

	public Optional<DownloadedAttachment> downloadNoticeAttachment(
			Long userId,
			Long trackedNoticeId,
			Long noticeVersionId,
			Long attachmentId
	) {
		Optional<OwnedTrackedNotice> owned = trackedNoticeRepository.findOwnedActiveById(userId, trackedNoticeId);
		if (owned.isEmpty()) {
			return Optional.empty();
		}
		Optional<NoticeAttachment> found = noticeAttachmentRepository
				.findByIdAndNoticeVersion_IdAndNoticeVersion_Notice_Id(
						attachmentId, noticeVersionId, owned.get().notice().getId());
		if (found.isEmpty()) {
			return Optional.empty();
		}
		NoticeAttachment attachment = found.get();
		try {
			Path root = storageRoot.toRealPath();
			Path relative = Path.of(attachment.getStorageKey());
			Path resolved = root.resolve(relative).normalize();
			if (relative.isAbsolute() || !resolved.startsWith(root)) {
				return Optional.empty();
			}
			Path file = resolved.toRealPath();
			if (!file.startsWith(root) || !Files.isRegularFile(file)) {
				return Optional.empty();
			}
			return Optional.of(new DownloadedAttachment(attachment.getFileName(), new FileSystemResource(file)));
		} catch (IOException | InvalidPathException exception) {
			return Optional.empty();
		}
	}

	private TrackedNoticeResponse toTrackedNoticeResponse(OwnedTrackedNotice row, boolean includeAttachments) {
		Notice notice = row.notice();
		NoticeVersionResponse latestVersion = noticeVersionRepository
				.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId())
				.map(version -> toVersionResponse(version, includeAttachments))
				.orElse(null);
		return TrackedNoticeResponse.from(row.trackedNotice(), notice, latestVersion);
	}

	private NoticeVersionResponse toVersionResponse(NoticeVersion version, boolean includeAttachments) {
		List<NoticeAttachmentResponse> attachments = includeAttachments
				? noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(version.getId()).stream()
						.map(NoticeAttachmentResponse::from)
						.toList()
				: List.of();
		return NoticeVersionResponse.from(version, attachments);
	}
}
