package com.bidpatch.server.analysis.domain;

import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.review.domain.Review;
import jakarta.persistence.CheckConstraint;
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
@Table(name = "analysis_attempts", uniqueConstraints = {
		@UniqueConstraint(name = "uk_analysis_attempts_key", columnNames = {"idempotency_key"}),
		@UniqueConstraint(name = "uk_analysis_attempts_external_id", columnNames = {"analysis_id"}),
		@UniqueConstraint(name = "uk_analysis_attempts_checklist", columnNames = {"checklist_id", "attempt_number"}),
		@UniqueConstraint(name = "uk_analysis_attempts_change", columnNames = {"notice_change_id", "attempt_number"}),
		@UniqueConstraint(name = "uk_analysis_attempts_review", columnNames = {"review_id", "attempt_number"})
}, check = {
		@CheckConstraint(name = "ck_analysis_attempts_number", constraint = "attempt_number > 0"),
		@CheckConstraint(name = "ck_analysis_attempts_target", constraint = "(checklist_id IS NOT NULL) + (notice_change_id IS NOT NULL) + (review_id IS NOT NULL) = 1")
})
public class AnalysisAttempt {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "checklist_id", nullable = true)
	private Long checklistId;

	@Column(name = "notice_change_id", nullable = true)
	private Long noticeChangeId;

	@Column(name = "review_id", nullable = true)
	private Long reviewId;

	@Column(name = "attempt_number", nullable = false)
	private int attemptNumber;

	@Column(name = "idempotency_key", nullable = false, length = 255, columnDefinition = "varchar(255) collate utf8mb4_0900_bin")
	private String idempotencyKey;

	@Column(name = "analysis_id", nullable = true, length = 255, columnDefinition = "varchar(255) collate utf8mb4_0900_bin")
	private String analysisId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "status", nullable = false, length = 32)
	private Status status;

	@Column(name = "next_run_at", nullable = true)
	private Instant nextRunAt;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "failure", nullable = true)
	private FailureDetails failure;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "poll_count", nullable = false, columnDefinition = "int not null default 0")
	private int pollCount;

	@Column(name = "not_found_count", nullable = false, columnDefinition = "int not null default 0")
	private int notFoundCount;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "checklist_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_analysis_attempts_checklist_id"))
	private Checklist checklist;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "notice_change_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_analysis_attempts_notice_change_id"))
	private NoticeChange noticeChange;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "review_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_analysis_attempts_review_id"))
	private Review review;

	protected AnalysisAttempt() {
	}

	public AnalysisAttempt(
			Long checklistId,
			Long noticeChangeId,
			Long reviewId,
			int attemptNumber,
			String idempotencyKey,
			String analysisId,
			Status status,
			Instant nextRunAt,
			Instant expiresAt,
			FailureDetails failure,
			Instant createdAt
	) {
		this.checklistId = checklistId;
		this.noticeChangeId = noticeChangeId;
		this.reviewId = reviewId;
		this.attemptNumber = attemptNumber;
		this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
		this.analysisId = analysisId;
		this.status = Objects.requireNonNull(status, "status");
		this.nextRunAt = nextRunAt;
		this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
		this.failure = failure;
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
		this.pollCount = 0;
		this.notFoundCount = 0;
	}

	public static AnalysisAttempt queuedForChecklist(
			Long checklistId,
			Long noticeVersionId,
			int attemptNumber,
			Instant now,
			Instant nextRunAt,
			Instant expiresAt
	) {
		Objects.requireNonNull(checklistId, "checklistId");
		Objects.requireNonNull(noticeVersionId, "noticeVersionId");
		if (attemptNumber <= 0) {
			throw new IllegalArgumentException("attemptNumber must be positive");
		}
		String key = "analysis:initial_checklist:" + noticeVersionId + ":" + attemptNumber;
		return new AnalysisAttempt(
				checklistId,
				null,
				null,
				attemptNumber,
				key,
				null,
				Status.QUEUED,
				Objects.requireNonNull(nextRunAt, "nextRunAt"),
				Objects.requireNonNull(expiresAt, "expiresAt"),
				null,
				Objects.requireNonNull(now, "now")
		);
	}

	public static AnalysisAttempt queuedForReview(
			Long reviewId,
			int attemptNumber,
			Instant now,
			Instant nextRunAt,
			Instant expiresAt
	) {
		Objects.requireNonNull(reviewId, "reviewId");
		if (attemptNumber <= 0) {
			throw new IllegalArgumentException("attemptNumber must be positive");
		}
		String key = "analysis:document_review:" + reviewId + ":" + attemptNumber;
		return new AnalysisAttempt(
				null,
				null,
				reviewId,
				attemptNumber,
				key,
				null,
				Status.QUEUED,
				Objects.requireNonNull(nextRunAt, "nextRunAt"),
				Objects.requireNonNull(expiresAt, "expiresAt"),
				null,
				Objects.requireNonNull(now, "now")
		);
	}

	public static AnalysisAttempt queuedForRevision(
			Long noticeChangeId,
			Long toVersionId,
			int attemptNumber,
			Instant now,
			Instant nextRunAt,
			Instant expiresAt
	) {
		Objects.requireNonNull(noticeChangeId, "noticeChangeId");
		Objects.requireNonNull(toVersionId, "toVersionId");
		if (attemptNumber <= 0) {
			throw new IllegalArgumentException("attemptNumber must be positive");
		}
		String key = "analysis:revision:" + toVersionId + ":" + attemptNumber;
		return new AnalysisAttempt(
				null,
				noticeChangeId,
				null,
				attemptNumber,
				key,
				null,
				Status.QUEUED,
				Objects.requireNonNull(nextRunAt, "nextRunAt"),
				Objects.requireNonNull(expiresAt, "expiresAt"),
				null,
				Objects.requireNonNull(now, "now")
		);
	}

	public void leaseUntil(Instant leaseUntil) {
		this.nextRunAt = Objects.requireNonNull(leaseUntil, "leaseUntil");
	}

	public void markSubmitted(String analysisId, Instant nextRunAt) {
		if (analysisId == null || analysisId.isBlank()) {
			throw new IllegalArgumentException("analysisId must not be blank");
		}
		this.analysisId = analysisId;
		this.status = Status.POLLING;
		this.nextRunAt = Objects.requireNonNull(nextRunAt, "nextRunAt");
		this.pollCount = 0;
		this.notFoundCount = 0;
	}

	public void scheduleBackoff(Instant nextRunAt) {
		this.pollCount++;
		this.nextRunAt = Objects.requireNonNull(nextRunAt, "nextRunAt");
	}

	public void scheduleNextPoll(Instant nextRunAt) {
		this.pollCount++;
		this.notFoundCount = 0;
		this.nextRunAt = Objects.requireNonNull(nextRunAt, "nextRunAt");
	}

	public void recordNotFound(Instant nextRunAt) {
		this.notFoundCount++;
		this.nextRunAt = Objects.requireNonNull(nextRunAt, "nextRunAt");
	}

	public void markSucceeded() {
		this.status = Status.SUCCEEDED;
		this.nextRunAt = null;
		this.failure = null;
	}

	public void markFailed(FailureDetails failure) {
		this.status = Status.FAILED;
		this.nextRunAt = null;
		this.failure = Objects.requireNonNull(failure, "failure");
	}

	public boolean isTerminal() {
		return this.status == Status.SUCCEEDED || this.status == Status.FAILED;
	}

	public Long getId() {
		return id;
	}

	public Long getChecklistId() {
		return checklistId;
	}

	public Long getNoticeChangeId() {
		return noticeChangeId;
	}

	public Long getReviewId() {
		return reviewId;
	}

	public int getAttemptNumber() {
		return attemptNumber;
	}

	public String getIdempotencyKey() {
		return idempotencyKey;
	}

	public String getAnalysisId() {
		return analysisId;
	}

	public Status getStatus() {
		return status;
	}

	public Instant getNextRunAt() {
		return nextRunAt;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public FailureDetails getFailure() {
		return failure;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public int getPollCount() {
		return pollCount;
	}

	public int getNotFoundCount() {
		return notFoundCount;
	}

	public enum Status {
		QUEUED, POLLING, SUCCEEDED, FAILED
	}
}
