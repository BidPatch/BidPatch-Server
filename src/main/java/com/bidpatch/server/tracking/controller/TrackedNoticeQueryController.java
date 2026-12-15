package com.bidpatch.server.tracking.controller;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.domain.NoticePublicMetadata;
import com.bidpatch.server.notice.repository.NoticePublicMetadataRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.user.security.AuthenticatedUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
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
	private final NoticePublicMetadataRepository publicMetadata;

	TrackedNoticeQueryController(EntityManager entityManager, NoticePublicMetadataRepository publicMetadata) {
		this.entityManager = entityManager;
		this.publicMetadata = publicMetadata;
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
		Map<Long, NoticePublicMetadata> metadata = publicMetadata.findAllById(rows.stream().map(row -> row.notice().getId()).toList()).stream()
				.collect(Collectors.toMap(NoticePublicMetadata::getNoticeId, Function.identity()));
		List<TrackedResponse> items = rows.stream().map(row -> response(row, metadata.get(row.notice().getId()))).toList();
		String next = results.size() > PAGE_SIZE ? rows.getLast().tracking().getId().toString() : null;
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Page(items, next));
	}

	@GetMapping("/{trackedNoticeId}")
	@Transactional(readOnly = true)
	ResponseEntity<TrackedResponse> detail(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long trackedNoticeId) {
		Optional<OwnedNotice> owned = entityManager.createQuery(OWNED_NOTICES + " and t.id = :id", Object[].class)
				.setParameter("userId", user.userId()).setParameter("id", trackedNoticeId)
				.getResultList().stream().findFirst().map(OwnedNotice::from);
		if (owned.isEmpty()) return ResponseEntity.notFound().build();
		OwnedNotice row = owned.get();
		NoticePublicMetadata metadata = publicMetadata.findById(row.notice().getId()).orElse(null);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response(row, metadata));
	}

	private TrackedResponse response(OwnedNotice row, NoticePublicMetadata metadata) {
		Notice notice = row.notice();
		VersionResponse latest = null;
		if (notice.getCollectionStatus() == Notice.CollectionStatus.READY) {
			latest = entityManager.createQuery("""
					select v from NoticeVersion v where v.notice.id = :noticeId order by v.versionNumber desc
					""", NoticeVersion.class).setParameter("noticeId", notice.getId()).setMaxResults(1)
					.getResultList().stream().findFirst().map(VersionResponse::from).orElse(null);
		}
		return new TrackedResponse(row.tracking().getId().toString(), notice.getNoticeNumber(), row.tracking().getTrackedAt(),
				notice.getStatus(), notice.getCollectionStatus(), latest, PublicMetadataResponse.from(metadata));
	}

	private record OwnedNotice(TrackedNotice tracking, Notice notice) {
		static OwnedNotice from(Object[] row) {
			return new OwnedNotice((TrackedNotice) row[0], (Notice) row[1]);
		}
	}

	record Page(List<TrackedResponse> items, String nextCursor) {}

	record TrackedResponse(String trackedNoticeId, String noticeNumber, Instant trackedAt, Notice.Status status,
			Notice.CollectionStatus collectionStatus, VersionResponse latestVersion, PublicMetadataResponse publicMetadata) {}

	record PublicMetadataResponse(String officialRevision, String title, Instant bidDeadlineAt, String noticeKind,
			String noticeAgency, String demandAgency, Instant publishedAt, String sourceUrl, Instant fetchedAt) {
		static PublicMetadataResponse from(NoticePublicMetadata row) {
			return row == null ? null : new PublicMetadataResponse(row.getOfficialRevision(), row.getTitle(),
					row.getBidDeadlineAt(), row.getNoticeKind(), row.getNoticeAgency(), row.getDemandAgency(),
					row.getPublishedAt(), row.getSourceUrl(), row.getFetchedAt());
		}
	}

	record VersionResponse(String id, int versionNumber, String officialRevision, String title, Instant bidDeadlineAt,
			String noticeKind, String noticeAgency, String demandAgency, Instant publishedAt, Instant collectedAt,
			String sourceUrl) {
		static VersionResponse from(NoticeVersion version) {
			return new VersionResponse(version.getId().toString(), version.getVersionNumber(), version.getOfficialRevision(),
					version.getTitle(), version.getBidDeadlineAt(), version.getNoticeKind(), version.getNoticeAgency(),
					version.getDemandAgency(), version.getPublishedAt(), version.getCollectedAt(), version.getSourceUrl());
		}
	}
}
