package com.bidpatch.server.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.dto.NoticeVersionPageResponse;
import com.bidpatch.server.tracking.dto.TrackedNoticePageResponse;
import com.bidpatch.server.tracking.dto.TrackedNoticeResponse;
import com.bidpatch.server.tracking.repository.OwnedTrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

class TrackedNoticeServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-15T06:00:00Z");

	private final TrackedNoticeRepository trackedNoticeRepository = mock(TrackedNoticeRepository.class);
	private final NoticeVersionRepository noticeVersionRepository = mock(NoticeVersionRepository.class);
	private final NoticeAttachmentRepository noticeAttachmentRepository = mock(NoticeAttachmentRepository.class);

	@TempDir
	Path storageRoot;

	@Test
	void listsTrackedNoticesWithNextCursorAndWithoutLoadingAttachments() {
		List<OwnedTrackedNotice> rows = new ArrayList<>();
		for (int i = 0; i < TrackedNoticeService.PAGE_SIZE + 1; i++) {
			long noticeId = 100L + i;
			long trackingId = 200L - i;
			Notice notice = notice(noticeId, "R26BK-" + i, Notice.Status.ACTIVE, null);
			TrackedNotice tracking = trackedNotice(trackingId, 1L, noticeId);
			rows.add(new OwnedTrackedNotice(tracking, notice));
		}
		when(trackedNoticeRepository.findOwnedActive(1L, Notice.Status.ACTIVE, null,
				PageRequest.of(0, TrackedNoticeService.PAGE_SIZE + 1))).thenReturn(rows);
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(any())).thenReturn(Optional.empty());

		TrackedNoticePageResponse response = service().getTrackedNotices(1L, Notice.Status.ACTIVE, null);

		assertThat(response.items()).hasSize(TrackedNoticeService.PAGE_SIZE);
		assertThat(response.nextCursor()).isEqualTo(Long.toString(200L - (TrackedNoticeService.PAGE_SIZE - 1)));
		verify(noticeAttachmentRepository, never()).findByNoticeVersion_IdOrderByIdAsc(any());
	}

	@Test
	void returnsTrackedNoticeDetailWithAttachmentsAndFailureDetails() {
		FailureDetails failure = new FailureDetails("NOTICE_ORIGINAL_UNAVAILABLE", "원본 조회 실패", true);
		Notice notice = notice(10L, "R26BK01503660", Notice.Status.ACTIVE, failure);
		TrackedNotice tracking = trackedNotice(20L, 1L, 10L);
		NoticeVersion version = version(30L, notice, 2, "003");
		NoticeAttachment attachment = attachment(40L, version, "제안요청서.pdf", "g2b-public/originals/rfp.pdf");
		when(trackedNoticeRepository.findOwnedActiveById(1L, 20L))
				.thenReturn(Optional.of(new OwnedTrackedNotice(tracking, notice)));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L))
				.thenReturn(Optional.of(version));
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(30L))
				.thenReturn(List.of(attachment));

		TrackedNoticeResponse response = service().getTrackedNotice(1L, 20L).orElseThrow();

		assertThat(response.trackedNoticeId()).isEqualTo("20");
		assertThat(response.noticeNumber()).isEqualTo("R26BK01503660");
		assertThat(response.collectionFailure().code()).isEqualTo("NOTICE_ORIGINAL_UNAVAILABLE");
		assertThat(response.collectionFailure().message()).isEqualTo("원본 조회 실패");
		assertThat(response.latestVersion().id()).isEqualTo("30");
		assertThat(response.latestVersion().attachments()).singleElement().satisfies(item -> {
			assertThat(item.id()).isEqualTo("40");
			assertThat(item.fileName()).isEqualTo("제안요청서.pdf");
		});
		assertThat(service().getTrackedNotice(2L, 20L)).isEmpty();
	}

	@Test
	void returnsNoticeVersionsUsingCursorPagination() {
		Notice notice = notice(10L, "R26BK01503660", Notice.Status.ACTIVE, null);
		TrackedNotice tracking = trackedNotice(20L, 1L, 10L);
		NoticeVersion v2 = version(32L, notice, 2, "001");
		NoticeVersion v1 = version(31L, notice, 1, "000");
		when(trackedNoticeRepository.findOwnedActiveById(1L, 20L))
				.thenReturn(Optional.of(new OwnedTrackedNotice(tracking, notice)));
		when(noticeVersionRepository.findByNotice_IdAndVersionNumberLessThanOrderByVersionNumberDesc(
				eq(10L), eq(3), eq(PageRequest.of(0, TrackedNoticeService.PAGE_SIZE + 1))))
				.thenReturn(List.of(v2, v1));
		when(noticeAttachmentRepository.findByNoticeVersion_IdOrderByIdAsc(any())).thenReturn(List.of());

		NoticeVersionPageResponse response = service().getNoticeVersions(1L, 20L, 3).orElseThrow();

		assertThat(response.items()).extracting("versionNumber").containsExactly(2, 1);
		assertThat(response.nextCursor()).isNull();
	}

	@Test
	void downloadsAttachmentInsideStorageRootAndRejectsTraversalOrSymlinkEscape() throws IOException {
		Path inside = storageRoot.resolve("g2b-public/originals/body.pdf");
		Files.createDirectories(inside.getParent());
		byte[] expectedBytes = "%PDF-1.6\ntest\n%%EOF".getBytes(StandardCharsets.UTF_8);
		Files.write(inside, expectedBytes);

		Path outside = Files.createTempFile("bidpatch-outside-", ".pdf");
		Path symlink = storageRoot.resolve("g2b-public/originals/escape.pdf");
		try {
			Files.writeString(outside, "secret");
			Files.createSymbolicLink(symlink, outside);

			Notice notice = notice(10L, "R26BK01503660", Notice.Status.ACTIVE, null);
			TrackedNotice tracking = trackedNotice(20L, 1L, 10L);
			NoticeVersion version = version(30L, notice, 1, "000");
			NoticeAttachment valid = attachment(41L, version, "공고문.pdf", "g2b-public/originals/body.pdf");
			NoticeAttachment traversal = attachment(42L, version, "탈출.pdf", "../outside.pdf");
			NoticeAttachment absolute = attachment(43L, version, "절대.pdf", outside.toAbsolutePath().toString());
			NoticeAttachment escapedSymlink = attachment(44L, version, "심볼릭.pdf", "g2b-public/originals/escape.pdf");

			when(trackedNoticeRepository.findOwnedActiveById(1L, 20L))
					.thenReturn(Optional.of(new OwnedTrackedNotice(tracking, notice)));
			when(noticeAttachmentRepository.findByIdAndNoticeVersion_IdAndNoticeVersion_Notice_Id(41L, 30L, 10L))
					.thenReturn(Optional.of(valid));
			when(noticeAttachmentRepository.findByIdAndNoticeVersion_IdAndNoticeVersion_Notice_Id(42L, 30L, 10L))
					.thenReturn(Optional.of(traversal));
			when(noticeAttachmentRepository.findByIdAndNoticeVersion_IdAndNoticeVersion_Notice_Id(43L, 30L, 10L))
					.thenReturn(Optional.of(absolute));
			when(noticeAttachmentRepository.findByIdAndNoticeVersion_IdAndNoticeVersion_Notice_Id(44L, 30L, 10L))
					.thenReturn(Optional.of(escapedSymlink));

			DownloadedAttachment downloaded = service().downloadNoticeAttachment(1L, 20L, 30L, 41L).orElseThrow();
			assertThat(downloaded.fileName()).isEqualTo("공고문.pdf");
			assertThat(downloaded.resource().getContentAsByteArray()).isEqualTo(expectedBytes);
			assertThat(service().downloadNoticeAttachment(1L, 20L, 30L, 42L)).isEmpty();
			assertThat(service().downloadNoticeAttachment(1L, 20L, 30L, 43L)).isEmpty();
			assertThat(service().downloadNoticeAttachment(1L, 20L, 30L, 44L)).isEmpty();
		} finally {
			Files.deleteIfExists(symlink);
			Files.deleteIfExists(outside);
		}
	}

	@Test
	void untracksOwnedNoticeIdempotentlyAndRejectsMissingOrForeignTracking() {
		TrackedNotice active = trackedNotice(20L, 1L, 10L);
		Instant previouslyUntrackedAt = Instant.parse("2026-12-14T10:00:00Z");
		TrackedNotice alreadyUntracked = new TrackedNotice(1L, 11L, NOW, previouslyUntrackedAt);
		ReflectionTestUtils.setField(alreadyUntracked, "id", 21L);
		when(trackedNoticeRepository.findByIdAndUserIdForUpdate(20L, 1L)).thenReturn(Optional.of(active));
		when(trackedNoticeRepository.findByIdAndUserIdForUpdate(21L, 1L)).thenReturn(Optional.of(alreadyUntracked));
		when(trackedNoticeRepository.findByIdAndUserIdForUpdate(20L, 2L)).thenReturn(Optional.empty());

		service().untrackTrackedNotice(1L, 20L);
		assertThat(active.getUntrackedAt()).isNotNull();

		service().untrackTrackedNotice(1L, 21L);
		assertThat(alreadyUntracked.getUntrackedAt()).isEqualTo(previouslyUntrackedAt);

		assertThatThrownBy(() -> service().untrackTrackedNotice(2L, 20L))
				.isInstanceOf(ApplicationException.class)
				.satisfies(error -> {
					ApplicationException exception = (ApplicationException) error;
					assertThat(exception.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
					assertThat(exception.getCode()).isEqualTo("RESOURCE_NOT_FOUND");
				});
	}

	private TrackedNoticeService service() {
		return new TrackedNoticeService(trackedNoticeRepository, noticeVersionRepository, noticeAttachmentRepository,
				storageRoot);
	}

	private static Notice notice(Long id, String number, Notice.Status status, FailureDetails failure) {
		Notice notice = new Notice(number, Notice.ProcurementRoute.SERVICE, status, NOW,
				failure == null ? Notice.CollectionStatus.READY : Notice.CollectionStatus.FAILED, failure, NOW);
		ReflectionTestUtils.setField(notice, "id", id);
		return notice;
	}

	private static TrackedNotice trackedNotice(Long id, Long userId, Long noticeId) {
		TrackedNotice trackedNotice = new TrackedNotice(userId, noticeId, NOW, null);
		ReflectionTestUtils.setField(trackedNotice, "id", id);
		return trackedNotice;
	}

	private static NoticeVersion version(Long id, Notice notice, int versionNumber, String revision) {
		NoticeVersion version = new NoticeVersion(notice, versionNumber, revision, "정정공고", "공고 제목",
				"공고기관", "수요기관", NOW, NOW.plusSeconds(3600), "https://www.g2b.go.kr/notice",
				"g2b-public/originals/body.pdf", "meta-hash", "snap-hash", NOW);
		ReflectionTestUtils.setField(version, "id", id);
		return version;
	}

	private static NoticeAttachment attachment(Long id, NoticeVersion version, String fileName, String storageKey) {
		NoticeAttachment attachment = new NoticeAttachment(version, fileName, "https://www.g2b.go.kr/file",
				storageKey, "a".repeat(64));
		ReflectionTestUtils.setField(attachment, "id", id);
		return attachment;
	}
}
