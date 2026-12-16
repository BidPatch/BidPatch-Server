package com.bidpatch.server.notice.checklist.domain;

import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.shared.domain.FailureDetails;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "checklists", uniqueConstraints = {
		@UniqueConstraint(name = "uk_checklists_version", columnNames = {"notice_version_id"})
})
public class Checklist {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@OneToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "notice_version_id", nullable = false)
	private NoticeVersion noticeVersion;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "status", nullable = false, length = 32)
	private Status status;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "failure", nullable = true)
	private FailureDetails failure;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "submission_units", nullable = true)
	private List<SubmissionUnit> submissionUnits;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	protected Checklist() {
	}

	public Checklist(
			NoticeVersion noticeVersion,
			Status status,
			FailureDetails failure,
			List<SubmissionUnit> submissionUnits,
			Instant createdAt,
			Instant updatedAt
	) {
		this.noticeVersion = Objects.requireNonNull(noticeVersion, "noticeVersion");
		this.status = Objects.requireNonNull(status, "status");
		this.failure = failure;
		this.submissionUnits = submissionUnits == null ? null : List.copyOf(submissionUnits);
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
		this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
	}

	public static Checklist queued(NoticeVersion noticeVersion, Instant now) {
		return new Checklist(noticeVersion, Status.QUEUED, null, null, now, now);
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
			this.updatedAt = now;
		}
	}

	public void markReady(List<SubmissionUnit> submissionUnits, Instant now) {
		Objects.requireNonNull(submissionUnits, "submissionUnits");
		Objects.requireNonNull(now, "now");
		this.status = Status.READY;
		this.failure = null;
		this.submissionUnits = List.copyOf(submissionUnits);
		this.updatedAt = now;
	}

	public void markFailed(FailureDetails failure, Instant now) {
		Objects.requireNonNull(failure, "failure");
		Objects.requireNonNull(now, "now");
		this.status = Status.FAILED;
		this.failure = failure;
		this.updatedAt = now;
	}

	public Long getId() {
		return id;
	}

	public NoticeVersion getNoticeVersion() {
		return noticeVersion;
	}

	public Status getStatus() {
		return status;
	}

	public FailureDetails getFailure() {
		return failure;
	}

	public List<SubmissionUnit> getSubmissionUnits() {
		return submissionUnits;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public enum Status {
		QUEUED, RUNNING, READY, FAILED
	}
}
