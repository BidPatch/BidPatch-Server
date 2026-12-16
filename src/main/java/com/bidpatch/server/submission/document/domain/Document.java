package com.bidpatch.server.submission.document.domain;

import com.bidpatch.server.tracking.domain.TrackedNotice;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

@Entity
@Table(name = "documents", uniqueConstraints = {
		@UniqueConstraint(name = "uk_documents_tracked_key", columnNames = {"tracked_notice_id", "idempotency_key"}),
		@UniqueConstraint(name = "uk_documents_replaces", columnNames = {"replaces_document_id"})
}, check = {
		@CheckConstraint(name = "ck_documents_size", constraint = "size_bytes >= 0")
})
public class Document {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "tracked_notice_id", nullable = false)
	private Long trackedNoticeId;

	@ManyToOne(fetch = FetchType.LAZY, optional = true)
	@JoinColumn(name = "replaces_document_id", nullable = true)
	private Document replacesDocument;

	@Column(name = "file_name", nullable = false, length = 255)
	private String fileName;

	@Column(name = "media_type", nullable = false, length = 127)
	private String mediaType;

	@Column(name = "size_bytes", nullable = false)
	private long sizeBytes;

	@Column(name = "storage_key", nullable = false, length = 512)
	private String storageKey;

	@Column(name = "idempotency_key", nullable = false, length = 255, columnDefinition = "varchar(255) collate utf8mb4_0900_bin")
	private String idempotencyKey;

	@Column(name = "request_fingerprint", nullable = false, length = 64)
	private String requestFingerprint;

	@Column(name = "uploaded_at", nullable = false)
	private Instant uploadedAt;

	@Column(name = "deleted_at", nullable = true)
	private Instant deletedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "tracked_notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_documents_tracked_notice_id"))
	private TrackedNotice trackedNotice;

	protected Document() {
	}

	public Document(
			Long trackedNoticeId,
			Document replacesDocument,
			String fileName,
			String mediaType,
			long sizeBytes,
			String storageKey,
			String idempotencyKey,
			String requestFingerprint,
			Instant uploadedAt,
			Instant deletedAt
	) {
		this.trackedNoticeId = Objects.requireNonNull(trackedNoticeId, "trackedNoticeId");
		this.replacesDocument = replacesDocument;
		this.fileName = Objects.requireNonNull(fileName, "fileName");
		this.mediaType = Objects.requireNonNull(mediaType, "mediaType");
		this.sizeBytes = sizeBytes;
		this.storageKey = Objects.requireNonNull(storageKey, "storageKey");
		this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
		this.requestFingerprint = Objects.requireNonNull(requestFingerprint, "requestFingerprint");
		this.uploadedAt = Objects.requireNonNull(uploadedAt, "uploadedAt");
		this.deletedAt = deletedAt;
	}

	public Long getId() {
		return id;
	}

	public Long getTrackedNoticeId() {
		return trackedNoticeId;
	}

	public Document getReplacesDocument() {
		return replacesDocument;
	}

	public String getFileName() {
		return fileName;
	}

	public String getMediaType() {
		return mediaType;
	}

	public long getSizeBytes() {
		return sizeBytes;
	}

	public String getStorageKey() {
		return storageKey;
	}

	public String getIdempotencyKey() {
		return idempotencyKey;
	}

	public String getRequestFingerprint() {
		return requestFingerprint;
	}

	public Instant getUploadedAt() {
		return uploadedAt;
	}

	public Instant getDeletedAt() {
		return deletedAt;
	}

	public boolean isDeleted() {
		return deletedAt != null;
	}

	public void softDelete(Instant deletedAt) {
		Objects.requireNonNull(deletedAt, "deletedAt");
		if (this.deletedAt == null) {
			this.deletedAt = deletedAt;
		}
	}
}
