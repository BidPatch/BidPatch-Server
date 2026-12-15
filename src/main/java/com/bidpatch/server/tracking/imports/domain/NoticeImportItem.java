package com.bidpatch.server.tracking.imports.domain;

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
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "notice_import_items", uniqueConstraints = {
		@UniqueConstraint(name = "uk_notice_import_items_position", columnNames = {"import_id", "position"})
})
public class NoticeImportItem {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "import_id", nullable = false)
	private NoticeImport noticeImport;

	@Column(name = "position", nullable = false)
	private int position;

	@Column(name = "notice_number", nullable = false, length = 64, columnDefinition = "varchar(64) collate utf8mb4_0900_bin")
	private String noticeNumber;

	// Keep the original column so earlier imports retain the revision they requested.
	@Column(name = "official_revision", nullable = true, length = 16)
	private String observedRevision;

	@Column(name = "confirmed_revision", nullable = true, length = 16)
	private String confirmedRevision;

	@Column(name = "collected_revision", nullable = true, length = 16)
	private String collectedRevision;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "tracking_outcome", nullable = true, length = 32)
	private Outcome trackingOutcome;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "outcome", nullable = true, length = 32)
	private Outcome outcome;

	@Column(name = "tracked_notice_id", nullable = true)
	private Long trackedNoticeId;

	@Column(name = "reason_code", nullable = true, length = 64)
	private String reasonCode;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "tracked_notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_notice_import_items_tracked_notice_id"))
	private TrackedNotice trackedNotice;

	protected NoticeImportItem() {
	}

	public NoticeImportItem(
			NoticeImport noticeImport,
			int position,
			String noticeNumber,
			String observedRevision,
			Outcome outcome,
			Long trackedNoticeId,
			String reasonCode
	) {
		this.noticeImport = Objects.requireNonNull(noticeImport, "noticeImport");
		this.position = position;
		this.noticeNumber = Objects.requireNonNull(noticeNumber, "noticeNumber");
		this.observedRevision = observedRevision;
		this.outcome = outcome;
		this.trackedNoticeId = trackedNoticeId;
		this.reasonCode = reasonCode;
	}

	public Long getId() {
		return id;
	}

	public NoticeImport getNoticeImport() {
		return noticeImport;
	}

	public int getPosition() {
		return position;
	}

	public String getNoticeNumber() {
		return noticeNumber;
	}

	public String getObservedRevision() {
		return observedRevision;
	}

	public String getConfirmedRevision() {
		return confirmedRevision;
	}

	public String getCollectedRevision() {
		return collectedRevision;
	}

	public Outcome getTrackingOutcome() {
		return trackingOutcome;
	}

	public Outcome getOutcome() {
		return outcome;
	}

	public Long getTrackedNoticeId() {
		return trackedNoticeId;
	}

	public String getReasonCode() {
		return reasonCode;
	}

	public void startTracking(Long trackedNoticeId, Outcome trackingOutcome, String confirmedRevision) {
		this.trackedNoticeId = Objects.requireNonNull(trackedNoticeId);
		this.trackingOutcome = Objects.requireNonNull(trackingOutcome);
		this.confirmedRevision = confirmedRevision;
	}

	public void finish(Outcome result, Long trackedNoticeId, String reasonCode, String confirmedRevision,
			String collectedRevision) {
		this.outcome = Objects.requireNonNull(result);
		this.trackedNoticeId = trackedNoticeId;
		this.reasonCode = reasonCode;
		this.confirmedRevision = confirmedRevision;
		this.collectedRevision = collectedRevision;
	}

	public enum Outcome {
		TRACKED, ALREADY_TRACKED, SKIPPED_ENDED, UNVERIFIED, FAILED
	}
}
