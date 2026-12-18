package com.bidpatch.server.notice.version.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.Objects;

@Entity
@Table(name = "notice_attachments")
public class NoticeAttachment {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "notice_version_id", nullable = false)
	private NoticeVersion noticeVersion;

	@Column(name = "file_name", nullable = false, length = 255)
	private String fileName;

	@Column(name = "source_url", nullable = false, columnDefinition = "text")
	private String sourceUrl;

	@Column(name = "storage_key", nullable = false, length = 512)
	private String storageKey;

	@Column(name = "content_sha256", nullable = false, length = 64)
	private String contentSha256;

	/** {@code atchDocDivNm} of the attachment-only API; {@code null} for general-lookup links and older rows. */
	@Column(name = "document_kind", nullable = true, length = 50)
	private String documentKind;

	/** {@code atchSno} of the attachment-only API; {@code null} for general-lookup links and older rows. */
	@Column(name = "source_sequence", nullable = true)
	private Integer sourceSequence;

	protected NoticeAttachment() {
	}

	public NoticeAttachment(
			NoticeVersion noticeVersion,
			String fileName,
			String sourceUrl,
			String storageKey,
			String contentSha256
	) {
		this(noticeVersion, fileName, sourceUrl, storageKey, contentSha256, null, null);
	}

	public NoticeAttachment(
			NoticeVersion noticeVersion,
			String fileName,
			String sourceUrl,
			String storageKey,
			String contentSha256,
			String documentKind,
			Integer sourceSequence
	) {
		this.noticeVersion = Objects.requireNonNull(noticeVersion, "noticeVersion");
		this.fileName = Objects.requireNonNull(fileName, "fileName");
		this.sourceUrl = Objects.requireNonNull(sourceUrl, "sourceUrl");
		this.storageKey = Objects.requireNonNull(storageKey, "storageKey");
		this.contentSha256 = Objects.requireNonNull(contentSha256, "contentSha256");
		this.documentKind = documentKind;
		this.sourceSequence = sourceSequence;
	}

	public Long getId() {
		return id;
	}

	public NoticeVersion getNoticeVersion() {
		return noticeVersion;
	}

	public String getFileName() {
		return fileName;
	}

	public String getSourceUrl() {
		return sourceUrl;
	}

	public String getStorageKey() {
		return storageKey;
	}

	public String getContentSha256() {
		return contentSha256;
	}

	public String getDocumentKind() {
		return documentKind;
	}

	public Integer getSourceSequence() {
		return sourceSequence;
	}
}
