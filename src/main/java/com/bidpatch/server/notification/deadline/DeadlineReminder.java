package com.bidpatch.server.notification.deadline;

import com.bidpatch.server.tracking.domain.TrackedNotice;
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
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 이미 알린 마감 시각. 같은 추적 공고·공식 차수에서 같은 시각의 기한은 한 번만 알린다.
 * 공식 차수를 모르면 빈 문자열로 저장한다(MySQL 고유 키는 NULL을 서로 다른 값으로 본다).
 */
@Entity
@Table(name = "deadline_reminders", uniqueConstraints = {
		@UniqueConstraint(name = "uk_deadline_reminders_tracked_revision_due",
				columnNames = {"tracked_notice_id", "official_revision", "due_at"})
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DeadlineReminder {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "tracked_notice_id", nullable = false)
	private Long trackedNoticeId;

	@Column(name = "official_revision", nullable = false, length = 16)
	private String officialRevision;

	@Column(name = "due_at", nullable = false)
	private Instant dueAt;

	@Column(name = "includes_bid_deadline", nullable = false)
	private boolean includesBidDeadline;

	@Column(name = "notification_id")
	private Long notificationId;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "tracked_notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_deadline_reminders_tracked_notice_id"))
	private TrackedNotice trackedNotice;

	public DeadlineReminder(
			Long trackedNoticeId,
			String officialRevision,
			Instant dueAt,
			boolean includesBidDeadline,
			Long notificationId,
			Instant createdAt
	) {
		this.trackedNoticeId = Objects.requireNonNull(trackedNoticeId, "trackedNoticeId");
		this.officialRevision = revisionKey(officialRevision);
		this.dueAt = Objects.requireNonNull(dueAt, "dueAt").truncatedTo(ChronoUnit.MICROS);
		this.includesBidDeadline = includesBidDeadline;
		this.notificationId = notificationId;
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt").truncatedTo(ChronoUnit.MICROS);
	}

	public static String revisionKey(String officialRevision) {
		return officialRevision == null ? "" : officialRevision.strip();
	}
}
