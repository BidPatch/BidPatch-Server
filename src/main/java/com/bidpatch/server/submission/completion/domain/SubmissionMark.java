package com.bidpatch.server.submission.completion.domain;

import com.bidpatch.server.tracking.domain.TrackedNotice;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "submission_marks")
public class SubmissionMark {

	@EmbeddedId
	private SubmissionMarkId id;

	@Column(name = "marked_at", nullable = false)
	private Instant markedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "tracked_notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_submission_marks_tracked_notice_id"))
	private TrackedNotice trackedNotice;

	protected SubmissionMark() {
	}

	public SubmissionMark(SubmissionMarkId id, Instant markedAt) {
		this.id = Objects.requireNonNull(id, "id");
		this.markedAt = Objects.requireNonNull(markedAt, "markedAt");
	}

	public SubmissionMarkId getId() {
		return id;
	}

	public Instant getMarkedAt() {
		return markedAt;
	}
}
