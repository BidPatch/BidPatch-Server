package com.bidpatch.server.notice.checklist.domain;

import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "checklist_items", uniqueConstraints = {
		@UniqueConstraint(name = "uk_checklist_items_position", columnNames = {"checklist_id", "position"}),
		@UniqueConstraint(name = "uk_checklist_items_previous", columnNames = {"checklist_id", "previous_item_id"})
}, check = {
		@CheckConstraint(name = "ck_checklist_items_position", constraint = "position > 0")
})
public class ChecklistItem {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "checklist_id", nullable = false)
	private Checklist checklist;

	@ManyToOne(fetch = FetchType.LAZY, optional = true)
	@JoinColumn(name = "previous_item_id", nullable = true)
	private ChecklistItem previousItem;

	@Column(name = "position", nullable = false)
	private int position;

	@Column(name = "title", nullable = false, length = 500)
	private String title;

	@Column(name = "applicability", nullable = true, columnDefinition = "text")
	private String applicability;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "required_documents", nullable = false)
	private List<String> requiredDocuments;

	@Column(name = "criteria", nullable = true, columnDefinition = "text")
	private String criteria;

	@Column(name = "due_at", nullable = true)
	private Instant dueAt;

	@Column(name = "submission_method", nullable = true, columnDefinition = "text")
	private String submissionMethod;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "evidence", nullable = false)
	private List<NoticeEvidence> evidence;

	protected ChecklistItem() {
	}

	public ChecklistItem(
			Checklist checklist,
			ChecklistItem previousItem,
			int position,
			String title,
			String applicability,
			List<String> requiredDocuments,
			String criteria,
			Instant dueAt,
			String submissionMethod,
			List<NoticeEvidence> evidence
	) {
		this.checklist = Objects.requireNonNull(checklist, "checklist");
		this.previousItem = previousItem;
		this.position = position;
		this.title = Objects.requireNonNull(title, "title");
		this.applicability = applicability;
		this.requiredDocuments = List.copyOf(requiredDocuments);
		this.criteria = criteria;
		this.dueAt = dueAt;
		this.submissionMethod = submissionMethod;
		this.evidence = List.copyOf(evidence);
	}

	public Long getId() {
		return id;
	}

	public Checklist getChecklist() {
		return checklist;
	}

	public ChecklistItem getPreviousItem() {
		return previousItem;
	}

	public int getPosition() {
		return position;
	}

	public String getTitle() {
		return title;
	}

	public String getApplicability() {
		return applicability;
	}

	public List<String> getRequiredDocuments() {
		return requiredDocuments;
	}

	public String getCriteria() {
		return criteria;
	}

	public Instant getDueAt() {
		return dueAt;
	}

	public String getSubmissionMethod() {
		return submissionMethod;
	}

	public List<NoticeEvidence> getEvidence() {
		return evidence;
	}
}
