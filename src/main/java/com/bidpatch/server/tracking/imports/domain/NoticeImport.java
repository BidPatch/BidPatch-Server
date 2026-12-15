package com.bidpatch.server.tracking.imports.domain;

import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.user.domain.User;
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
@Table(name = "notice_imports", uniqueConstraints = {
		@UniqueConstraint(name = "uk_notice_imports_user_key", columnNames = {"user_id", "idempotency_key"})
})
public class NoticeImport {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "status", nullable = false, length = 32)
	private Status status;

	@Column(name = "idempotency_key", nullable = false, length = 255, columnDefinition = "varchar(255) collate utf8mb4_0900_bin")
	private String idempotencyKey;

	@Column(name = "request_fingerprint", nullable = false, length = 64)
	private String requestFingerprint;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "failure", nullable = true)
	private FailureDetails failure;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Column(name = "worker_token", length = 36)
	private String workerToken;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "user_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_notice_imports_user_id"))
	private User user;

	protected NoticeImport() {
	}

	public NoticeImport(
			Long userId,
			Status status,
			String idempotencyKey,
			String requestFingerprint,
			FailureDetails failure,
			Instant createdAt,
			Instant updatedAt
	) {
		this.userId = Objects.requireNonNull(userId, "userId");
		this.status = Objects.requireNonNull(status, "status");
		this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
		this.requestFingerprint = Objects.requireNonNull(requestFingerprint, "requestFingerprint");
		this.failure = failure;
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
		this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
	}

	public Long getId() {
		return id;
	}

	public Long getUserId() {
		return userId;
	}

	public Status getStatus() {
		return status;
	}

	public String getIdempotencyKey() {
		return idempotencyKey;
	}

	public String getRequestFingerprint() {
		return requestFingerprint;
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

	public boolean canBeClaimed(Instant staleBefore) {
		return status == Status.QUEUED || (status == Status.RUNNING && updatedAt.isBefore(staleBefore));
	}

	public void claim(String token, Instant now) {
		status = Status.RUNNING;
		workerToken = Objects.requireNonNull(token);
		updatedAt = now;
	}

	public boolean isClaimedBy(String token) {
		return status == Status.RUNNING && token.equals(workerToken);
	}

	public void recordProgress(Instant now, FailureDetails itemFailure) {
		updatedAt = now;
		if (itemFailure != null && (failure == null || (!failure.retryable() && itemFailure.retryable()))) {
			failure = itemFailure;
		}
	}

	public void finish(Status result, Instant now) {
		status = result;
		updatedAt = now;
		workerToken = null;
	}

	public enum Status {
		QUEUED, RUNNING, COMPLETED, PARTIAL_FAILED, FAILED
	}
}
