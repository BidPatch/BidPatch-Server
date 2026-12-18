package com.bidpatch.server.notice.change.domain;

import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.shared.domain.FailureDetails;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "notice_changes", uniqueConstraints = {
		@UniqueConstraint(name = "uk_notice_changes_to_version", columnNames = {"to_version_id"})
}, check = {
		@CheckConstraint(name = "ck_notice_changes_different_versions", constraint = "from_version_id <> to_version_id")
})
public class NoticeChange {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "from_version_id", nullable = false)
	private NoticeVersion fromVersion;

	@OneToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "to_version_id", nullable = false)
	private NoticeVersion toVersion;

	@Column(name = "detected_at", nullable = false)
	private Instant detectedAt;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "comparison_status", nullable = false, length = 32)
	private ComparisonStatus comparisonStatus;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "changes", nullable = true)
	private List<ChangeItem> changes;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "failure", nullable = true)
	private FailureDetails failure;

	protected NoticeChange() {
	}

	public NoticeChange(
			NoticeVersion fromVersion,
			NoticeVersion toVersion,
			Instant detectedAt,
			ComparisonStatus comparisonStatus,
			List<ChangeItem> changes,
			FailureDetails failure
	) {
		this.fromVersion = Objects.requireNonNull(fromVersion, "fromVersion");
		this.toVersion = Objects.requireNonNull(toVersion, "toVersion");
		this.detectedAt = Objects.requireNonNull(detectedAt, "detectedAt");
		this.comparisonStatus = Objects.requireNonNull(comparisonStatus, "comparisonStatus");
		this.changes = changes == null ? null : List.copyOf(changes);
		this.failure = failure;
	}

	public static NoticeChange queued(NoticeVersion fromVersion, NoticeVersion toVersion, Instant detectedAt) {
		return new NoticeChange(fromVersion, toVersion, detectedAt, ComparisonStatus.QUEUED, null, null);
	}

	public void markRunning() {
		if (this.comparisonStatus == ComparisonStatus.QUEUED) {
			this.comparisonStatus = ComparisonStatus.RUNNING;
			this.failure = null;
		}
	}

	public void requeue() {
		if (this.comparisonStatus != ComparisonStatus.READY) {
			this.comparisonStatus = ComparisonStatus.QUEUED;
			this.failure = null;
		}
	}

	public void markReady(List<ChangeItem> changes) {
		Objects.requireNonNull(changes, "changes");
		this.comparisonStatus = ComparisonStatus.READY;
		this.changes = List.copyOf(changes);
		this.failure = null;
	}

	public void markFailed(FailureDetails failure) {
		Objects.requireNonNull(failure, "failure");
		this.comparisonStatus = ComparisonStatus.FAILED;
		this.failure = failure;
	}

	public Long getId() {
		return id;
	}

	public NoticeVersion getFromVersion() {
		return fromVersion;
	}

	public NoticeVersion getToVersion() {
		return toVersion;
	}

	public Instant getDetectedAt() {
		return detectedAt;
	}

	public ComparisonStatus getComparisonStatus() {
		return comparisonStatus;
	}

	public List<ChangeItem> getChanges() {
		return changes;
	}

	public FailureDetails getFailure() {
		return failure;
	}

	public enum ComparisonStatus {
		QUEUED, RUNNING, READY, FAILED
	}
}
