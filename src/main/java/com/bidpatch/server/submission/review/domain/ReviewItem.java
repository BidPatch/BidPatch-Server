package com.bidpatch.server.submission.review.domain;

import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "review_items", uniqueConstraints = {
		@UniqueConstraint(name = "uk_review_items_requirement", columnNames = {"review_id", "checklist_item_id"})
})
public class ReviewItem {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "review_id", nullable = false)
	private Review review;

	@Column(name = "checklist_item_id", nullable = false)
	private Long checklistItemId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "status", nullable = false, length = 32)
	private Status status;

	@Column(name = "reason", nullable = false, columnDefinition = "text")
	private String reason;

	@Column(name = "next_action", nullable = true, columnDefinition = "text")
	private String nextAction;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "notice_evidence", nullable = false)
	private List<NoticeEvidence> noticeEvidence;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "document_evidence", nullable = false)
	private List<DocumentEvidence> documentEvidence;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "checklist_item_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_review_items_checklist_item_id"))
	private ChecklistItem checklistItem;

	protected ReviewItem() {
	}

	public ReviewItem(
			Review review,
			Long checklistItemId,
			Status status,
			String reason,
			String nextAction,
			List<NoticeEvidence> noticeEvidence,
			List<DocumentEvidence> documentEvidence
	) {
		this.review = Objects.requireNonNull(review, "review");
		this.checklistItemId = Objects.requireNonNull(checklistItemId, "checklistItemId");
		this.status = Objects.requireNonNull(status, "status");
		this.reason = Objects.requireNonNull(reason, "reason");
		this.nextAction = nextAction;
		this.noticeEvidence = List.copyOf(noticeEvidence);
		this.documentEvidence = List.copyOf(documentEvidence);
	}

	public Long getId() {
		return id;
	}

	public Review getReview() {
		return review;
	}

	public Long getChecklistItemId() {
		return checklistItemId;
	}

	public Status getStatus() {
		return status;
	}

	public String getReason() {
		return reason;
	}

	public String getNextAction() {
		return nextAction;
	}

	public List<NoticeEvidence> getNoticeEvidence() {
		return noticeEvidence;
	}

	public List<DocumentEvidence> getDocumentEvidence() {
		return documentEvidence;
	}

	public enum Status {
		SATISFIED, NEEDS_UPDATE, MISSING, NEEDS_CONFIRMATION
	}
}
