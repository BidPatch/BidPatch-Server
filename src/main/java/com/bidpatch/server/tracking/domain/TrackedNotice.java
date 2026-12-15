package com.bidpatch.server.tracking.domain;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.user.domain.User;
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
@Table(name = "tracked_notices", uniqueConstraints = {
		@UniqueConstraint(name = "uk_tracked_notices_user_notice", columnNames = {"user_id", "notice_id"})
})
public class TrackedNotice {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Column(name = "notice_id", nullable = false)
	private Long noticeId;

	@Column(name = "tracked_at", nullable = false)
	private Instant trackedAt;

	@Column(name = "untracked_at", nullable = true)
	private Instant untrackedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "user_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_tracked_notices_user_id"))
	private User user;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_tracked_notices_notice_id"))
	private Notice notice;

	protected TrackedNotice() {
	}

	public TrackedNotice(Long userId, Long noticeId, Instant trackedAt, Instant untrackedAt) {
		this.userId = Objects.requireNonNull(userId, "userId");
		this.noticeId = Objects.requireNonNull(noticeId, "noticeId");
		this.trackedAt = Objects.requireNonNull(trackedAt, "trackedAt");
		this.untrackedAt = untrackedAt;
	}

	public Long getId() {
		return id;
	}

	public Long getUserId() {
		return userId;
	}

	public Long getNoticeId() {
		return noticeId;
	}

	public Instant getTrackedAt() {
		return trackedAt;
	}

	public Instant getUntrackedAt() {
		return untrackedAt;
	}

	public void resumeTracking(Instant now) {
		trackedAt = Objects.requireNonNull(now);
		untrackedAt = null;
	}

	public void untrack(Instant now) {
		Instant timestamp = Objects.requireNonNull(now, "now");
		if (untrackedAt == null) {
			untrackedAt = timestamp;
		}
	}
}
