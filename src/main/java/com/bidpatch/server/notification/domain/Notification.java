package com.bidpatch.server.notification.domain;

import com.bidpatch.server.tracking.domain.TrackedNotice;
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
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "notifications", uniqueConstraints = {
		@UniqueConstraint(name = "uk_notifications_dedup_key", columnNames = {"dedup_key"})
}, indexes = {
		@Index(name = "idx_notifications_user_id_id", columnList = "user_id, id"),
		@Index(name = "idx_notifications_user_read_at", columnList = "user_id, read_at")
})
public class Notification {

	private static final int MAX_TITLE_LENGTH = 200;
	private static final int MAX_BODY_LENGTH = 500;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Column(name = "tracked_notice_id", nullable = true)
	private Long trackedNoticeId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "type", nullable = false, length = 48)
	private NotificationType type;

	@Column(name = "title", nullable = false, length = MAX_TITLE_LENGTH)
	private String title;

	@Column(name = "body", nullable = false, length = MAX_BODY_LENGTH)
	private String body;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "target_tab", nullable = false, length = 32)
	private NotificationTargetTab targetTab;

	@Column(name = "notice_version_id", nullable = true)
	private Long noticeVersionId;

	@Column(name = "change_id", nullable = true)
	private Long changeId;

	@Column(name = "review_id", nullable = true)
	private Long reviewId;

	@Column(name = "dedup_key", nullable = false, length = 160)
	private String dedupKey;

	@Column(name = "read_at", nullable = true)
	private Instant readAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "user_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_notifications_user_id"))
	private User user;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "tracked_notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_notifications_tracked_notice_id"))
	private TrackedNotice trackedNotice;

	protected Notification() {
	}

	public Notification(
			Long userId,
			Long trackedNoticeId,
			NotificationType type,
			String title,
			String body,
			NotificationTargetTab targetTab,
			Long noticeVersionId,
			Long changeId,
			Long reviewId,
			String dedupKey,
			Instant createdAt
	) {
		this.userId = Objects.requireNonNull(userId, "userId");
		this.trackedNoticeId = trackedNoticeId;
		this.type = Objects.requireNonNull(type, "type");
		this.title = clamp(Objects.requireNonNull(title, "title").strip(), MAX_TITLE_LENGTH);
		this.body = clamp(Objects.requireNonNull(body, "body").strip(), MAX_BODY_LENGTH);
		this.targetTab = Objects.requireNonNull(targetTab, "targetTab");
		this.noticeVersionId = noticeVersionId;
		this.changeId = changeId;
		this.reviewId = reviewId;
		this.dedupKey = Objects.requireNonNull(dedupKey, "dedupKey").strip();
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt").truncatedTo(ChronoUnit.MICROS);
	}

	public void markRead(Instant now) {
		Objects.requireNonNull(now, "now");
		if (this.readAt == null) {
			this.readAt = now.truncatedTo(ChronoUnit.MICROS);
		}
	}

	public boolean isRead() {
		return readAt != null;
	}

	public Long getId() {
		return id;
	}

	public Long getUserId() {
		return userId;
	}

	public Long getTrackedNoticeId() {
		return trackedNoticeId;
	}

	public NotificationType getType() {
		return type;
	}

	public String getTitle() {
		return title;
	}

	public String getBody() {
		return body;
	}

	public NotificationTargetTab getTargetTab() {
		return targetTab;
	}

	public Long getNoticeVersionId() {
		return noticeVersionId;
	}

	public Long getChangeId() {
		return changeId;
	}

	public Long getReviewId() {
		return reviewId;
	}

	public String getDedupKey() {
		return dedupKey;
	}

	public Instant getReadAt() {
		return readAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	private static String clamp(String value, int maxLength) {
		if (value.length() <= maxLength) {
			return value;
		}
		return value.substring(0, maxLength - 1) + "…";
	}
}
