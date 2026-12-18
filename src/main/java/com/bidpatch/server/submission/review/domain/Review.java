package com.bidpatch.server.submission.review.domain;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.tracking.domain.TrackedNotice;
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
import java.time.Instant;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "reviews", uniqueConstraints = {
		@UniqueConstraint(name = "uk_reviews_inputs", columnNames = {"tracked_notice_id", "checklist_id", "document_set_hash"})
})
public class Review {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "tracked_notice_id", nullable = false)
	private Long trackedNoticeId;

	@Column(name = "checklist_id", nullable = false)
	private Long checklistId;

	@Column(name = "document_set_hash", nullable = false, length = 64)
	private String documentSetHash;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "status", nullable = false, length = 32)
	private Status status;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "trigger_source", nullable = true, length = 24)
	private TriggerSource triggerSource;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "failure", nullable = true)
	private FailureDetails failure;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Column(name = "completed_at", nullable = true)
	private Instant completedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "tracked_notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_reviews_tracked_notice_id"))
	private TrackedNotice trackedNotice;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "checklist_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_reviews_checklist_id"))
	private Checklist checklist;

	protected Review() {
	}

	public Review(
			Long trackedNoticeId,
			Long checklistId,
			String documentSetHash,
			Status status,
			FailureDetails failure,
			Instant createdAt,
			Instant updatedAt,
			Instant completedAt
	) {
		this(trackedNoticeId, checklistId, documentSetHash, status, TriggerSource.MANUAL,
				failure, createdAt, updatedAt, completedAt);
	}

	public Review(
			Long trackedNoticeId,
			Long checklistId,
			String documentSetHash,
			Status status,
			TriggerSource triggerSource,
			FailureDetails failure,
			Instant createdAt,
			Instant updatedAt,
			Instant completedAt
	) {
		this.trackedNoticeId = Objects.requireNonNull(trackedNoticeId, "trackedNoticeId");
		this.checklistId = Objects.requireNonNull(checklistId, "checklistId");
		this.documentSetHash = Objects.requireNonNull(documentSetHash, "documentSetHash");
		this.status = Objects.requireNonNull(status, "status");
		this.triggerSource = triggerSource == null ? TriggerSource.MANUAL : triggerSource;
		this.failure = failure;
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
		this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
		this.completedAt = completedAt;
	}

	public static Review queued(Long trackedNoticeId, Long checklistId, String documentSetHash, Instant now) {
		return queued(trackedNoticeId, checklistId, documentSetHash, TriggerSource.MANUAL, now);
	}

	public static Review queued(
			Long trackedNoticeId,
			Long checklistId,
			String documentSetHash,
			TriggerSource triggerSource,
			Instant now
	) {
		return new Review(trackedNoticeId, checklistId, documentSetHash, Status.QUEUED, triggerSource,
				null, now, now, null);
	}

	public void updateTriggerSource(TriggerSource triggerSource) {
		this.triggerSource = triggerSource == null ? TriggerSource.MANUAL : triggerSource;
	}

	public void markRunning(Instant now) {
		Objects.requireNonNull(now, "now");
		if (this.status == Status.QUEUED) {
			this.status = Status.RUNNING;
			this.failure = null;
			this.updatedAt = now;
		}
	}

	public void requeue(Instant now) {
		Objects.requireNonNull(now, "now");
		if (this.status != Status.READY) {
			this.status = Status.QUEUED;
			this.failure = null;
			this.completedAt = null;
			this.updatedAt = now;
		}
	}

	public void markReady(Instant now) {
		Objects.requireNonNull(now, "now");
		this.status = Status.READY;
		this.failure = null;
		this.completedAt = now;
		this.updatedAt = now;
	}

	public void markFailed(FailureDetails failure, Instant now) {
		Objects.requireNonNull(failure, "failure");
		Objects.requireNonNull(now, "now");
		this.status = Status.FAILED;
		this.failure = failure;
		this.completedAt = null;
		this.updatedAt = now;
	}

	public Long getId() {
		return id;
	}

	public Long getTrackedNoticeId() {
		return trackedNoticeId;
	}

	public Long getChecklistId() {
		return checklistId;
	}

	public String getDocumentSetHash() {
		return documentSetHash;
	}

	public Status getStatus() {
		return status;
	}

	public TriggerSource getTriggerSource() {
		return triggerSource == null ? TriggerSource.MANUAL : triggerSource;
	}

	public FailureDetails getFailure() {
		return failure;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public Instant getCompletedAt() {
		return completedAt;
	}

	public enum Status {
		QUEUED, RUNNING, READY, FAILED
	}

	public enum TriggerSource {
		MANUAL, AUTO_REVISION
	}
}
