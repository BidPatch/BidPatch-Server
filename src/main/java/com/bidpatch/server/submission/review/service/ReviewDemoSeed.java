package com.bidpatch.server.submission.review.service;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.user.domain.User;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("review-demo")
public class ReviewDemoSeed {

	private static final String NOTICE_NUMBER = "DEMO-BIDPATCH-REVIEW";
	private static final String EMAIL = "bidpatch-demo@example.invalid";
	private static final String TITLE = "유사 사업 실적증명서";
	private static final String CRITERIA = "유사 사업 수행 실적 2건 이상";
	private static final String EXCERPT = "유사 사업 수행 실적 2건 이상에 대한 실적증명서를 제출해야 합니다.";
	private final EntityManager entities;

	public ReviewDemoSeed(EntityManager entities) {
		this.entities = entities;
	}

	@Transactional
	public SeedData prepare(List<Fixture> fixtures) {
		Instant now = Instant.now();
		Notice notice = entities.createQuery("select n from Notice n where n.noticeNumber = :number", Notice.class)
				.setParameter("number", NOTICE_NUMBER).getResultList().stream().findFirst().orElseGet(() -> save(
						new Notice(NOTICE_NUMBER, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
								now, Notice.CollectionStatus.READY, null, now)));
		User user = entities.createQuery("select u from User u where u.email = :email", User.class)
				.setParameter("email", EMAIL).getResultList().stream().findFirst()
				.orElseGet(() -> save(new User("검토 데모", EMAIL, "LOCAL_DEMO_NO_LOGIN")));
		TrackedNotice tracked = entities.createQuery("""
				select t from TrackedNotice t where t.userId = :userId and t.noticeId = :noticeId and t.untrackedAt is null
				""", TrackedNotice.class).setParameter("userId", user.getId()).setParameter("noticeId", notice.getId())
				.getResultList().stream().findFirst()
				.orElseGet(() -> save(new TrackedNotice(user.getId(), notice.getId(), now, null)));
		NoticeVersion version = entities.createQuery("""
				select v from NoticeVersion v where v.notice.id = :noticeId and v.versionNumber = 1
				""", NoticeVersion.class).setParameter("noticeId", notice.getId()).getResultList().stream().findFirst()
				.orElseGet(() -> save(new NoticeVersion(notice, 1, "001", "용역", "통합 업무 시스템 개선 용역 (데모)",
						"시연 기관", "시연 기관", now, null, null, "demo-checklist", "0".repeat(64), "0".repeat(64), now)));
		Checklist checklist = entities.createQuery("select c from Checklist c where c.noticeVersion.id = :versionId", Checklist.class)
				.setParameter("versionId", version.getId()).getResultList().stream().findFirst()
				.orElseGet(() -> save(new Checklist(version, Checklist.Status.READY, null, List.of(), now, now)));
		ChecklistItem item = entities.createQuery("""
				select i from ChecklistItem i where i.checklist.id = :checklistId and i.position = 1
				""", ChecklistItem.class).setParameter("checklistId", checklist.getId()).getResultList().stream().findFirst()
				.orElseGet(() -> save(new ChecklistItem(checklist, null, 1, TITLE, null, List.of("실적증명서"),
						CRITERIA, null, null, List.of(new NoticeEvidence(version.getId(), null, "예제 체크리스트", EXCERPT)))));

		ManifestChecklist manifestChecklist = new ManifestChecklist(checklist.getId().toString(), version.getId().toString(),
				checklist.getStatus().name(), List.of(new ManifestItem(item.getId().toString(), item.getTitle(),
						item.getApplicability(), item.getRequiredDocuments(), item.getCriteria(), item.getDueAt(),
						item.getSubmissionMethod(), item.getEvidence().stream().map(ManifestEvidence::new).toList(),
						item.getPosition(), null)));
		List<ManifestReview> manifest = new ArrayList<>();
		Map<String, Long> reviewIds = new LinkedHashMap<>();
		for (Fixture fixture : fixtures) {
			String key = "demo-review:" + fixture.scenario();
			Document document = entities.createQuery("""
					select d from Document d where d.trackedNoticeId = :trackedId and d.idempotencyKey = :key
					""", Document.class).setParameter("trackedId", tracked.getId()).setParameter("key", key)
					.getResultList().stream().findFirst().orElseGet(() -> save(new Document(tracked.getId(), null,
							fixture.fileName(), "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
							fixture.size(), fixture.fileName(), key, fixture.sha256(), now, null)));
			if (!Objects.equals(document.getRequestFingerprint(), fixture.sha256())) {
				throw new IllegalStateException("저장된 예제 서류와 원본의 해시가 다릅니다. 개별 데모 DB와 폴더를 사용해 주세요.");
			}
			Review review = entities.createQuery("""
					select r from Review r where r.trackedNoticeId = :trackedId and r.checklistId = :checklistId
					and r.documentSetHash = :hash
					""", Review.class).setParameter("trackedId", tracked.getId()).setParameter("checklistId", checklist.getId())
					.setParameter("hash", fixture.sha256()).getResultList().stream().findFirst().orElseGet(() -> {
						Review created = save(new Review(tracked.getId(), checklist.getId(), fixture.sha256(),
								Review.Status.QUEUED, null, now, now, null));
						save(new ReviewDocument(created, document.getId()));
						return created;
					});
			reviewIds.put(fixture.scenario(), review.getId());
			manifest.add(new ManifestReview(review.getId().toString(), manifestChecklist, List.of(new ManifestDocument(
					document.getId().toString(), document.getFileName(), document.getStorageKey(), fixture.sha256()))));
		}
		return new SeedData(Map.copyOf(reviewIds), new Manifest(List.copyOf(manifest)));
	}

	private <T> T save(T entity) {
		entities.persist(entity);
		return entity;
	}

	public record Fixture(String scenario, String fileName, long size, String sha256) {
	}

	public record SeedData(Map<String, Long> reviewIds, Manifest manifest) {
	}

	public record Manifest(List<ManifestReview> reviews) {
	}

	public record ManifestReview(String id, ManifestChecklist checklist, List<ManifestDocument> documents) {
	}

	public record ManifestChecklist(String id, String noticeVersionId, String status, List<ManifestItem> items) {
	}

	public record ManifestItem(String id, String title, String applicability, List<String> requiredDocuments,
			String criteria, Instant dueAt, String submissionMethod, List<ManifestEvidence> evidence,
			int position, String previousItemId) {
	}

	public record ManifestEvidence(String noticeVersionId, String attachmentId, String location, String excerpt) {
		ManifestEvidence(NoticeEvidence evidence) {
			this(evidence.noticeVersionId().toString(), evidence.attachmentId() == null ? null : evidence.attachmentId().toString(),
					evidence.location(), evidence.excerpt());
		}
	}

	public record ManifestDocument(String id, String file_name, String storage_key, String content_sha256) {
	}
}
