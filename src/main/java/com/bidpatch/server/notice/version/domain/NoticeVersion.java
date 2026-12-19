package com.bidpatch.server.notice.version.domain;

import com.bidpatch.server.notice.domain.Notice;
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
import java.util.Objects;

@Entity
@Table(name = "notice_versions", uniqueConstraints = {
		@UniqueConstraint(name = "uk_notice_versions_number", columnNames = {"notice_id", "version_number"})
}, check = {
		@CheckConstraint(name = "ck_notice_versions_number", constraint = "version_number > 0")
})
public class NoticeVersion {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "notice_id", nullable = false)
	private Notice notice;

	@Column(name = "version_number", nullable = false)
	private int versionNumber;

	@Column(name = "official_revision", nullable = true, length = 16)
	private String officialRevision;

	@Column(name = "notice_kind", nullable = true, length = 100)
	private String noticeKind;

	@Column(name = "title", nullable = false, length = 500)
	private String title;

	@Column(name = "notice_agency", nullable = true, length = 255)
	private String noticeAgency;

	@Column(name = "demand_agency", nullable = true, length = 255)
	private String demandAgency;

	@Column(name = "published_at", nullable = true)
	private Instant publishedAt;

	@Column(name = "bid_deadline_at", nullable = true)
	private Instant bidDeadlineAt;

	@Column(name = "source_url", nullable = true, columnDefinition = "text")
	private String sourceUrl;

	@Column(name = "document_ref", nullable = false, length = 512)
	private String documentRef;

	@Column(name = "source_metadata_hash", nullable = false, length = 64)
	private String sourceMetadataHash;

	@Column(name = "snapshot_hash", nullable = false, length = 64)
	private String snapshotHash;

	@Column(name = "collected_at", nullable = false)
	private Instant collectedAt;

	protected NoticeVersion() {
	}

	public NoticeVersion(
			Notice notice,
			int versionNumber,
			String officialRevision,
			String noticeKind,
			String title,
			String noticeAgency,
			String demandAgency,
			Instant publishedAt,
			Instant bidDeadlineAt,
			String sourceUrl,
			String documentRef,
			String sourceMetadataHash,
			String snapshotHash,
			Instant collectedAt
	) {
		this.notice = Objects.requireNonNull(notice, "notice");
		this.versionNumber = versionNumber;
		this.officialRevision = officialRevision;
		this.noticeKind = noticeKind;
		this.title = Objects.requireNonNull(title, "title");
		this.noticeAgency = noticeAgency;
		this.demandAgency = demandAgency;
		this.publishedAt = publishedAt;
		this.bidDeadlineAt = bidDeadlineAt;
		this.sourceUrl = sourceUrl;
		this.documentRef = Objects.requireNonNull(documentRef, "documentRef");
		this.sourceMetadataHash = Objects.requireNonNull(sourceMetadataHash, "sourceMetadataHash");
		this.snapshotHash = Objects.requireNonNull(snapshotHash, "snapshotHash");
		this.collectedAt = Objects.requireNonNull(collectedAt, "collectedAt");
	}

	/**
	 * Records the general-lookup fingerprint of a re-download whose files and fields matched this version.
	 * Only the comparison fingerprint changes: the stored originals, attachments, and snapshot hash stay as
	 * collected, so the version remains immutable for checklists and reviews.
	 */
	public void refreshSourceMetadataHash(String sourceMetadataHash) {
		this.sourceMetadataHash = Objects.requireNonNull(sourceMetadataHash, "sourceMetadataHash");
	}

	public Long getId() {
		return id;
	}

	public Notice getNotice() {
		return notice;
	}

	public int getVersionNumber() {
		return versionNumber;
	}

	public String getOfficialRevision() {
		return officialRevision;
	}

	public String getNoticeKind() {
		return noticeKind;
	}

	public String getTitle() {
		return title;
	}

	public String getNoticeAgency() {
		return noticeAgency;
	}

	public String getDemandAgency() {
		return demandAgency;
	}

	public Instant getPublishedAt() {
		return publishedAt;
	}

	public Instant getBidDeadlineAt() {
		return bidDeadlineAt;
	}

	public String getSourceUrl() {
		return sourceUrl;
	}

	public String getDocumentRef() {
		return documentRef;
	}

	public String getSourceMetadataHash() {
		return sourceMetadataHash;
	}

	public String getSnapshotHash() {
		return snapshotHash;
	}

	public Instant getCollectedAt() {
		return collectedAt;
	}
}
