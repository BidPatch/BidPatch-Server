package com.bidpatch.server.notice.domain;

import com.bidpatch.server.shared.domain.FailureDetails;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "notices", uniqueConstraints = {
		@UniqueConstraint(name = "uk_notices_number", columnNames = {"notice_number"})
})
public class Notice {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "notice_number", nullable = false, length = 64, columnDefinition = "varchar(64) collate utf8mb4_0900_bin")
	private String noticeNumber;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "procurement_route", nullable = true, length = 32)
	private ProcurementRoute procurementRoute;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "status", nullable = false, length = 32)
	private Status status;

	@Column(name = "last_status_checked_at", nullable = true)
	private Instant lastStatusCheckedAt;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "collection_status", nullable = false, length = 32)
	private CollectionStatus collectionStatus;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "collection_failure", nullable = true)
	private FailureDetails collectionFailure;

	@Column(name = "last_content_verified_at", nullable = true)
	private Instant lastContentVerifiedAt;

	@Column(name = "collection_import_id")
	private Long collectionImportId;

	// Fence older downloads while a newer revision is pending or needs a retry.
	@Column(name = "collection_revision", length = 16)
	private String collectionRevision;

	protected Notice() {
	}

	public Notice(
			String noticeNumber,
			ProcurementRoute procurementRoute,
			Status status,
			Instant lastStatusCheckedAt,
			CollectionStatus collectionStatus,
			FailureDetails collectionFailure,
			Instant lastContentVerifiedAt
	) {
		this.noticeNumber = Objects.requireNonNull(noticeNumber, "noticeNumber");
		this.procurementRoute = procurementRoute;
		this.status = Objects.requireNonNull(status, "status");
		this.lastStatusCheckedAt = lastStatusCheckedAt;
		this.collectionStatus = Objects.requireNonNull(collectionStatus, "collectionStatus");
		this.collectionFailure = collectionFailure;
		this.lastContentVerifiedAt = lastContentVerifiedAt;
	}

	public Long getId() {
		return id;
	}

	public String getNoticeNumber() {
		return noticeNumber;
	}

	public ProcurementRoute getProcurementRoute() {
		return procurementRoute;
	}

	public Status getStatus() {
		return status;
	}

	public Instant getLastStatusCheckedAt() {
		return lastStatusCheckedAt;
	}

	public CollectionStatus getCollectionStatus() {
		return collectionStatus;
	}

	public FailureDetails getCollectionFailure() {
		return collectionFailure;
	}

	public Instant getLastContentVerifiedAt() {
		return lastContentVerifiedAt;
	}

	public String getCollectionRevision() {
		return collectionRevision;
	}

	public void updatePublicStatus(ProcurementRoute route, Status status, Instant now) {
		procurementRoute = Objects.requireNonNull(route);
		this.status = Objects.requireNonNull(status);
		lastStatusCheckedAt = Objects.requireNonNull(now);
	}

	public void startCollection(Long importId, String revision) {
		collectionImportId = Objects.requireNonNull(importId);
		collectionRevision = revision;
		collectionStatus = CollectionStatus.RUNNING;
		collectionFailure = null;
	}

	public boolean isCollectingFor(Long importId) {
		return collectionStatus == CollectionStatus.RUNNING && importId.equals(collectionImportId);
	}

	public void finishCollection(Instant verifiedAt) {
		collectionStatus = CollectionStatus.READY;
		collectionFailure = null;
		collectionImportId = null;
		collectionRevision = null;
		lastContentVerifiedAt = Objects.requireNonNull(verifiedAt);
	}

	public void recordContentVerified(Instant verifiedAt) {
		lastContentVerifiedAt = Objects.requireNonNull(verifiedAt);
	}

	public void failCollection(FailureDetails failure) {
		collectionStatus = CollectionStatus.FAILED;
		collectionFailure = Objects.requireNonNull(failure);
		collectionImportId = null;
	}

	public enum ProcurementRoute {
		SERVICE, GOODS, WORKS, FOREIGN
	}

	public enum Status {
		ACTIVE, ENDED, UNKNOWN
	}

	public enum CollectionStatus {
		QUEUED, RUNNING, READY, FAILED
	}
}
