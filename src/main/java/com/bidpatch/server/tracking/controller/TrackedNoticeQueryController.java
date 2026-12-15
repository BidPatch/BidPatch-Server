package com.bidpatch.server.tracking.controller;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.user.security.AuthenticatedUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tracked-notices")
class TrackedNoticeQueryController {

	private static final int PAGE_SIZE = 50;
	private static final String OWNED_NOTICES = """
			select t, n from TrackedNotice t, Notice n
			where t.noticeId = n.id and t.userId = :userId and t.untrackedAt is null
			""";
	private final EntityManager entityManager;
	private final Path storageRoot;

	TrackedNoticeQueryController(EntityManager entityManager,
			@Value("${BIDPATCH_STORAGE_ROOT:./storage}") String storageRoot) {
		this.entityManager = entityManager;
		this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
	}

	@GetMapping
	@Transactional(readOnly = true)
	ResponseEntity<Page> list(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) Notice.Status status, @RequestParam(required = false) Long cursor) {
		StringBuilder queryText = new StringBuilder(OWNED_NOTICES);
		if (status != null) queryText.append(" and n.status = :status");
		if (cursor != null) queryText.append(" and t.id < :cursor");
		queryText.append(" order by t.id desc");
		TypedQuery<Object[]> query = entityManager.createQuery(queryText.toString(), Object[].class)
				.setParameter("userId", user.userId()).setMaxResults(PAGE_SIZE + 1);
		if (status != null) query.setParameter("status", status);
		if (cursor != null) query.setParameter("cursor", cursor);

		List<Object[]> results = query.getResultList();
		List<OwnedNotice> rows = results.stream().limit(PAGE_SIZE).map(OwnedNotice::from).toList();
		List<TrackedResponse> items = rows.stream().map(row -> response(row, false)).toList();
		String next = results.size() > PAGE_SIZE ? rows.getLast().tracking().getId().toString() : null;
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Page(items, next));
	}

	@GetMapping("/{trackedNoticeId}")
	@Transactional(readOnly = true)
	ResponseEntity<TrackedResponse> detail(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long trackedNoticeId) {
		return findOwnedNotice(user.userId(), trackedNoticeId)
				.map(row -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response(row, true)))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}

	@GetMapping("/{trackedNoticeId}/versions")
	@Transactional(readOnly = true)
	ResponseEntity<VersionPage> versions(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long trackedNoticeId,
			@RequestParam(required = false) Integer cursor) {
		Optional<OwnedNotice> owned = findOwnedNotice(user.userId(), trackedNoticeId);
		if (owned.isEmpty()) return ResponseEntity.notFound().build();
		String query = "select v from NoticeVersion v where v.notice.id = :noticeId"
				+ (cursor == null ? "" : " and v.versionNumber < :cursor") + " order by v.versionNumber desc";
		TypedQuery<NoticeVersion> versions = entityManager.createQuery(query, NoticeVersion.class)
				.setParameter("noticeId", owned.get().notice().getId()).setMaxResults(PAGE_SIZE + 1);
		if (cursor != null) versions.setParameter("cursor", cursor);
		List<NoticeVersion> results = versions.getResultList();
		List<VersionResponse> items = results.stream().limit(PAGE_SIZE).map(version -> versionResponse(version, true)).toList();
		String next = results.size() > PAGE_SIZE ? Integer.toString(items.getLast().versionNumber()) : null;
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new VersionPage(items, next));
	}

	@GetMapping("/{trackedNoticeId}/versions/{noticeVersionId}/attachments/{attachmentId}/download")
	@Transactional(readOnly = true)
	ResponseEntity<Resource> downloadAttachment(@AuthenticationPrincipal AuthenticatedUser user,
			@PathVariable Long trackedNoticeId, @PathVariable Long noticeVersionId, @PathVariable Long attachmentId) {
		Optional<OwnedNotice> owned = findOwnedNotice(user.userId(), trackedNoticeId);
		if (owned.isEmpty()) return ResponseEntity.notFound().build();
		Optional<NoticeAttachment> found = entityManager.createQuery("""
				select a from NoticeAttachment a where a.id = :attachmentId and a.noticeVersion.id = :versionId
				and a.noticeVersion.notice.id = :noticeId
				""", NoticeAttachment.class)
				.setParameter("attachmentId", attachmentId).setParameter("versionId", noticeVersionId)
				.setParameter("noticeId", owned.get().notice().getId()).getResultList().stream().findFirst();
		if (found.isEmpty()) return ResponseEntity.notFound().build();
		NoticeAttachment attachment = found.get();
		try {
			Path root = storageRoot.toRealPath();
			Path relative = Path.of(attachment.getStorageKey());
			Path path = root.resolve(relative).normalize();
			if (relative.isAbsolute() || !path.startsWith(root)) return ResponseEntity.notFound().build();
			Path file = path.toRealPath();
			if (!file.startsWith(root) || !Files.isRegularFile(file)) return ResponseEntity.notFound().build();
			String disposition = ContentDisposition.attachment().filename(attachment.getFileName(), StandardCharsets.UTF_8)
					.build().toString();
			return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
					.header(HttpHeaders.CONTENT_DISPOSITION, disposition).header("X-Content-Type-Options", "nosniff")
					.body(new FileSystemResource(file));
		} catch (IOException | InvalidPathException exception) {
			return ResponseEntity.notFound().build();
		}
	}

	private Optional<OwnedNotice> findOwnedNotice(Long userId, Long trackedNoticeId) {
		return entityManager.createQuery(OWNED_NOTICES + " and t.id = :id", Object[].class)
				.setParameter("userId", userId).setParameter("id", trackedNoticeId)
				.getResultList().stream().findFirst().map(OwnedNotice::from);
	}

	private TrackedResponse response(OwnedNotice row, boolean includeAttachments) {
		Notice notice = row.notice();
		VersionResponse latest = entityManager.createQuery("""
				select v from NoticeVersion v where v.notice.id = :noticeId order by v.versionNumber desc
				""", NoticeVersion.class).setParameter("noticeId", notice.getId()).setMaxResults(1)
				.getResultList().stream().findFirst().map(version -> versionResponse(version, includeAttachments)).orElse(null);
		FailureDetails failure = notice.getCollectionFailure();
		return new TrackedResponse(row.tracking().getId().toString(), notice.getNoticeNumber(), row.tracking().getTrackedAt(),
				notice.getStatus(), notice.getCollectionStatus(), latest,
				failure == null ? null : new CollectionFailure(failure.code(), failure.detail(), failure.retryable()));
	}

	private VersionResponse versionResponse(NoticeVersion version, boolean includeAttachments) {
		List<AttachmentResponse> attachments = includeAttachments ? entityManager.createQuery("""
				select a from NoticeAttachment a where a.noticeVersion.id = :versionId order by a.id
				""", NoticeAttachment.class).setParameter("versionId", version.getId()).getResultList().stream()
				.map(a -> new AttachmentResponse(a.getId().toString(), a.getFileName(), a.getSourceUrl())).toList() : List.of();
		return new VersionResponse(version.getId().toString(), version.getVersionNumber(), version.getOfficialRevision(),
				version.getTitle(), version.getBidDeadlineAt(), version.getNoticeKind(), version.getNoticeAgency(),
				version.getDemandAgency(), version.getPublishedAt(), version.getCollectedAt(), version.getSourceUrl(), attachments);
	}

	private record OwnedNotice(TrackedNotice tracking, Notice notice) {
		static OwnedNotice from(Object[] row) {
			return new OwnedNotice((TrackedNotice) row[0], (Notice) row[1]);
		}
	}

	record Page(List<TrackedResponse> items, String nextCursor) {}
	record VersionPage(List<VersionResponse> items, String nextCursor) {}

	record TrackedResponse(String trackedNoticeId, String noticeNumber, Instant trackedAt, Notice.Status status,
			Notice.CollectionStatus collectionStatus, VersionResponse latestVersion, CollectionFailure collectionFailure) {}

	record CollectionFailure(String code, String message, boolean retryable) {}
	record AttachmentResponse(String id, String fileName, String sourceUrl) {}

	record VersionResponse(String id, int versionNumber, String officialRevision, String title, Instant bidDeadlineAt,
			String noticeKind, String noticeAgency, String demandAgency, Instant publishedAt, Instant collectedAt,
			String sourceUrl, List<AttachmentResponse> attachments) {}
}
