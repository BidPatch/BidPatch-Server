package com.bidpatch.server.notice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "notice_public_metadata")
public class NoticePublicMetadata {

	@Id
	@Column(name = "notice_id")
	private Long noticeId;

	@Column(name = "official_revision", length = 16)
	private String officialRevision;

	@Column(name = "title", nullable = false, length = 500)
	private String title;

	@Column(name = "notice_kind", length = 100)
	private String noticeKind;

	@Column(name = "notice_agency", length = 255)
	private String noticeAgency;

	@Column(name = "demand_agency", length = 255)
	private String demandAgency;

	@Column(name = "published_at")
	private Instant publishedAt;

	@Column(name = "bid_deadline_at")
	private Instant bidDeadlineAt;

	@Column(name = "source_url", columnDefinition = "text")
	private String sourceUrl;

	@Column(name = "payload_ref", nullable = false, length = 512)
	private String payloadRef;

	@Column(name = "payload_sha256", nullable = false, length = 64)
	private String payloadSha256;

	@Column(name = "fetched_at", nullable = false)
	private Instant fetchedAt;

	@OneToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_notice_public_metadata_notice_id"))
	private Notice notice;

	protected NoticePublicMetadata() {
	}

	public NoticePublicMetadata(Long noticeId, String officialRevision, String title, String noticeKind,
			String noticeAgency, String demandAgency, Instant publishedAt, Instant bidDeadlineAt,
			String sourceUrl, String payloadRef, String payloadSha256, Instant fetchedAt) {
		this.noticeId = Objects.requireNonNull(noticeId);
		this.officialRevision = officialRevision;
		this.title = Objects.requireNonNull(title);
		this.noticeKind = noticeKind;
		this.noticeAgency = noticeAgency;
		this.demandAgency = demandAgency;
		this.publishedAt = publishedAt;
		this.bidDeadlineAt = bidDeadlineAt;
		this.sourceUrl = sourceUrl;
		this.payloadRef = Objects.requireNonNull(payloadRef);
		this.payloadSha256 = Objects.requireNonNull(payloadSha256);
		this.fetchedAt = Objects.requireNonNull(fetchedAt);
	}

	public Long getNoticeId() { return noticeId; }
	public String getOfficialRevision() { return officialRevision; }
	public String getTitle() { return title; }
	public String getNoticeKind() { return noticeKind; }
	public String getNoticeAgency() { return noticeAgency; }
	public String getDemandAgency() { return demandAgency; }
	public Instant getPublishedAt() { return publishedAt; }
	public Instant getBidDeadlineAt() { return bidDeadlineAt; }
	public String getSourceUrl() { return sourceUrl; }
	public String getPayloadRef() { return payloadRef; }
	public String getPayloadSha256() { return payloadSha256; }
	public Instant getFetchedAt() { return fetchedAt; }
}
