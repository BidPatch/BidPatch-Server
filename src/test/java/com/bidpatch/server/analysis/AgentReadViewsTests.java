package com.bidpatch.server.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.user.domain.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
class AgentReadViewsTests {

	@PersistenceContext
	private EntityManager entityManager;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@Transactional
	@Sql(scripts = "/db/ai-read-views-v1.sql", config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
	void exposesVersionedInputsAndOnlyFilesPinnedToTheSameTrackedNotice() {
		Instant now = Instant.parse("2026-12-12T03:04:05Z");
		User user = persist(new User("검토자", "agent-views-owner@example.com", "test-hash"));
		User anotherUser = persist(new User("다른 검토자", "agent-views-another@example.com", "test-hash"));
		Notice notice = persist(new Notice("R26BK-AGENT-TEST", null, Notice.Status.ACTIVE, now,
				Notice.CollectionStatus.READY, null, null));
		Notice anotherNotice = persist(new Notice("R26BK-AGENT-ANOTHER", null, Notice.Status.ACTIVE, now,
				Notice.CollectionStatus.READY, null, null));
		TrackedNotice tracking = persist(new TrackedNotice(user.getId(), notice.getId(), now, null));
		TrackedNotice anotherTracking = persist(new TrackedNotice(anotherUser.getId(), notice.getId(), now, null));
		NoticeVersion oldVersion = persist(new NoticeVersion(notice, 1, "000", null, "최초 공고", null, null,
				now, null, null, "notices/000/body.pdf", "old-metadata-hash", "old-snapshot-hash", now));
		NoticeVersion version = persist(new NoticeVersion(notice, 2, "001", null, "정정 공고", null, null,
				now, null, "https://example.com/notices/001", "notices/001/body.pdf", "metadata-hash", "snapshot-hash", now));
		NoticeVersion otherVersion = persist(new NoticeVersion(anotherNotice, 1, null, null, "다른 공고", null, null,
				now, null, null, "notices/another/body.pdf", "other-metadata-hash", "other-snapshot-hash", now));
		persist(new NoticeAttachment(oldVersion, "기존.docx", "https://example.com/old.docx",
				"notices/000/reference.docx", "a".repeat(64)));
		NoticeAttachment attachment = persist(new NoticeAttachment(version, "정정.docx",
				"https://example.com/current.docx", "notices/001/reference.docx", "b".repeat(64)));
		NoticeEvidence evidence = new NoticeEvidence(version.getId(), attachment.getId(), "1쪽", "제안서 제출");
		Checklist checklist = persist(new Checklist(version, Checklist.Status.READY, null, List.of(), now, now));
		Checklist otherChecklist = persist(new Checklist(otherVersion, Checklist.Status.READY, null, List.of(), now, now));
		ChecklistItem item = persist(new ChecklistItem(checklist, null, 1, "제안서 제출", null,
				List.of("제안서"), null, now, "전자 제출", List.of(evidence)));
		Document original = persist(new Document(tracking.getId(), null, "original.pdf", "application/pdf", 1024,
				"documents/original.pdf", "original-test-key", "request-fingerprint", now, now));
		persist(new Document(tracking.getId(), original, "updated.pdf", "application/pdf", 1024,
				"documents/updated.pdf", "updated-test-key", "request-fingerprint", now, null));
		Document foreign = persist(new Document(anotherTracking.getId(), null, "foreign.pdf", "application/pdf", 1024,
				"documents/foreign.pdf", "foreign-test-key", "request-fingerprint", now, null));
		Review review = persist(new Review(tracking.getId(), checklist.getId(), "document-set-hash",
				Review.Status.QUEUED, null, now, now, null));
		persist(new ReviewDocument(review, original.getId()));
		persist(new ReviewDocument(review, foreign.getId()));
		Review inconsistent = persist(new Review(tracking.getId(), otherChecklist.getId(), "other-document-set-hash",
				Review.Status.QUEUED, null, now, now, null));
		persist(new ReviewDocument(inconsistent, original.getId()));
		entityManager.flush();

		assertThat(jdbc.queryForMap("SELECT notice_number, version_number, official_revision, body_storage_key "
				+ "FROM ai_notice_versions_v1 WHERE notice_version_id = ?", version.getId()))
				.containsEntry("notice_number", "R26BK-AGENT-TEST")
				.containsEntry("version_number", 2)
				.containsEntry("official_revision", "001")
				.containsEntry("body_storage_key", "notices/001/body.pdf");
		assertThat(jdbc.queryForList("SELECT attachment_id, storage_key, content_sha256 "
				+ "FROM ai_notice_attachments_v1 WHERE notice_version_id = ?", version.getId()))
				.singleElement().satisfies(row -> assertThat(row)
						.containsEntry("attachment_id", attachment.getId())
						.containsEntry("storage_key", "notices/001/reference.docx")
						.containsEntry("content_sha256", "b".repeat(64)));
		assertThat(jdbc.queryForMap("SELECT notice_version_id, status FROM ai_checklists_v1 WHERE checklist_id = ?",
				checklist.getId())).containsEntry("notice_version_id", version.getId()).containsEntry("status", "READY");
		assertThat(jdbc.queryForMap("SELECT checklist_item_id, position, title, previous_item_id "
				+ "FROM ai_checklist_items_v1 WHERE checklist_id = ?", checklist.getId()))
				.containsEntry("checklist_item_id", item.getId())
				.containsEntry("position", 1)
				.containsEntry("title", "제안서 제출")
				.containsEntry("previous_item_id", null);
		assertThat(jdbc.queryForObject("SELECT evidence FROM ai_checklist_items_v1 WHERE checklist_item_id = ?",
				String.class, item.getId())).contains("제안서 제출", "attachmentId");

		assertThat(jdbc.queryForObject("SELECT checklist_id FROM ai_reviews_v1 WHERE review_id = ?",
				Long.class, review.getId())).isEqualTo(checklist.getId());
		assertThat(jdbc.queryForList("SELECT * FROM ai_reviews_v1 WHERE review_id = ?", inconsistent.getId())).isEmpty();
		assertThat(jdbc.queryForList("SELECT * FROM ai_review_documents_v1 WHERE review_id = ?", inconsistent.getId())).isEmpty();
		List<Map<String, Object>> pinnedFiles = jdbc.queryForList(
				"SELECT document_id, file_name, storage_key FROM ai_review_documents_v1 WHERE review_id = ?", review.getId());
		assertThat(pinnedFiles).hasSize(2)
				.anySatisfy(row -> assertThat(row).containsEntry("document_id", original.getId())
						.containsEntry("file_name", "original.pdf").containsEntry("storage_key", "documents/original.pdf"))
				.anySatisfy(row -> assertThat(row).containsEntry("document_id", foreign.getId())
						.containsEntry("file_name", null).containsEntry("storage_key", null));
	}

	private <T> T persist(T entity) {
		entityManager.persist(entity);
		return entity;
	}
}
