package com.bidpatch.server.mail.outbox;

import com.bidpatch.server.notification.domain.Notification;
import com.bidpatch.server.notification.domain.NotificationType;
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
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

/**
 * 인앱 알림과 같은 트랜잭션에서 만들고 {@link EmailOutboxWorker}가 보내는 메일 한 통.
 * 보완 메일은 발송 직전에도 현재 서류와 검토 결과가 일치해야 한다.
 */
@Entity
@Table(name = "email_outbox", uniqueConstraints = {
		@UniqueConstraint(name = "uk_email_outbox_dedup_key", columnNames = {"dedup_key"}),
		@UniqueConstraint(name = "uk_email_outbox_notification_id", columnNames = {"notification_id"})
}, indexes = {
		@Index(name = "idx_email_outbox_status_next_attempt", columnList = "status, next_attempt_at")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EmailOutbox {

	public static final int MAX_SUBJECT_LENGTH = 200;
	private static final int MAX_ERROR_LENGTH = 500;

	public enum Status {
		PENDING, SENDING, SENT, FAILED, SKIPPED, WAITING_APPROVAL, REJECTED, CANCELLED
	}

	// 기존 상태와 시각 컬럼은 과거 발송 기록을 읽기 위해 유지한다.
	static final String LEGACY_REVIEW_TEMPLATE = "AUTO_REVIEW_ACTION_REQUIRED";
	public static final String AUTO_REVIEW_TEMPLATE = "AUTO_REVIEW_ACTION_REQUIRED_V2";
	public static final Duration AUTO_REVIEW_TTL = Duration.ofHours(24);

	@Version
	@ColumnDefault("0")
	@Column(name = "revision", nullable = false)
	private long revision;

	@Column(name = "simulated")
	private Boolean simulated;

	@Column(name = "approved_at")
	private Instant approvedAt;

	@Column(name = "rejected_at")
	private Instant rejectedAt;

	@Column(name = "cancelled_at")
	private Instant cancelledAt;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Column(name = "tracked_notice_id")
	private Long trackedNoticeId;

	@Column(name = "notification_id")
	private Long notificationId;

	@Column(name = "template_code", nullable = false, length = 48)
	private String templateCode;

	@Column(name = "dedup_key", nullable = false, length = 160)
	private String dedupKey;

	@Column(name = "recipient_email", nullable = false, length = 254)
	private String recipientEmail;

	@Column(name = "subject", nullable = false, length = MAX_SUBJECT_LENGTH)
	private String subject;

	@Column(name = "text_body", nullable = false, columnDefinition = "mediumtext")
	private String textBody;

	@Column(name = "html_body", columnDefinition = "mediumtext")
	private String htmlBody;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 16)
	private Status status;

	@Column(name = "attempt_count", nullable = false)
	private int attemptCount;

	@Column(name = "next_attempt_at", nullable = false)
	private Instant nextAttemptAt;

	@Column(name = "locked_until")
	private Instant lockedUntil;

	@Column(name = "expires_at")
	private Instant expiresAt;

	@Column(name = "sent_at")
	private Instant sentAt;

	@Column(name = "last_error", length = MAX_ERROR_LENGTH)
	private String lastError;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "user_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_email_outbox_user_id"))
	private User user;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "tracked_notice_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_email_outbox_tracked_notice_id"))
	private TrackedNotice trackedNotice;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "notification_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_email_outbox_notification_id"))
	private Notification notification;

	public EmailOutbox(
			Long userId,
			Long trackedNoticeId,
			Long notificationId,
			String templateCode,
			String dedupKey,
			String recipientEmail,
			String subject,
			String textBody,
			String htmlBody,
			Instant expiresAt,
			boolean simulated,
			Instant now
	) {
		Instant created = micros(Objects.requireNonNull(now, "now"));
		this.userId = Objects.requireNonNull(userId, "userId");
		this.trackedNoticeId = trackedNoticeId;
		this.notificationId = notificationId;
		this.templateCode = Objects.requireNonNull(templateCode, "templateCode");
		this.dedupKey = Objects.requireNonNull(dedupKey, "dedupKey");
		this.recipientEmail = Objects.requireNonNull(recipientEmail, "recipientEmail");
		this.subject = clamp(Objects.requireNonNull(subject, "subject"), MAX_SUBJECT_LENGTH);
		this.textBody = Objects.requireNonNull(textBody, "textBody");
		this.htmlBody = htmlBody;
		this.simulated = simulated;
		this.expiresAt = expiresAt == null ? null : micros(expiresAt);
		if (LEGACY_REVIEW_TEMPLATE.equals(templateCode)) {
			throw new IllegalArgumentException("이전 보완 메일 코드로는 새 메일을 만들 수 없습니다.");
		}
		if (isAutoReviewMail()) {
			Instant limit = created.plus(AUTO_REVIEW_TTL);
			if (this.expiresAt == null || this.expiresAt.isAfter(limit)) {
				this.expiresAt = limit;
			}
		}
		this.status = Status.PENDING;
		this.attemptCount = 0;
		this.nextAttemptAt = created;
		this.createdAt = created;
		this.updatedAt = created;
	}

	public boolean isAutoReviewMail() {
		return AUTO_REVIEW_TEMPLATE.equals(templateCode);
	}

	/** 인앱 유형은 그대로 두고 자동 발송이 가능한 메일 코드만 연결한다. */
	public NotificationType notificationType() {
		if (isAutoReviewMail()) {
			return NotificationType.AUTO_REVIEW_ACTION_REQUIRED;
		}
		if (NotificationType.REVISION_READY.name().equals(templateCode)) {
			return NotificationType.REVISION_READY;
		}
		if (NotificationType.DEADLINE_APPROACHING.name().equals(templateCode)) {
			return NotificationType.DEADLINE_APPROACHING;
		}
		return null;
	}

	void claim(Instant now, Instant lockUntil) {
		boolean due = status == Status.PENDING && !nextAttemptAt.isAfter(now);
		boolean abandoned = status == Status.SENDING && lockedUntil != null && lockedUntil.isBefore(now);
		if ((!due && !abandoned) || LEGACY_REVIEW_TEMPLATE.equals(templateCode)) {
			throw new IllegalStateException("발송할 수 없는 메일입니다.");
		}
		this.status = Status.SENDING;
		this.attemptCount++;
		this.lockedUntil = micros(lockUntil);
		this.updatedAt = micros(now);
	}

	void markSent(Instant now) {
		this.status = Status.SENT;
		this.sentAt = micros(now);
		this.lockedUntil = null;
		this.lastError = null;
		this.updatedAt = micros(now);
	}

	void markRetry(Instant now, Instant nextAttemptAt, String error) {
		this.status = Status.PENDING;
		this.nextAttemptAt = micros(nextAttemptAt);
		this.lockedUntil = null;
		this.lastError = clamp(error, MAX_ERROR_LENGTH);
		this.updatedAt = micros(now);
	}

	void markFailed(Instant now, String error) {
		this.status = Status.FAILED;
		this.lockedUntil = null;
		this.lastError = clamp(error, MAX_ERROR_LENGTH);
		this.updatedAt = micros(now);
	}

	public void markSkipped(Instant now, String reason) {
		this.status = Status.SKIPPED;
		this.lockedUntil = null;
		this.lastError = clamp(reason, MAX_ERROR_LENGTH);
		this.updatedAt = micros(now);
	}

	private static Instant micros(Instant value) {
		return value.truncatedTo(ChronoUnit.MICROS);
	}

	private static String clamp(String value, int max) {
		if (value == null) {
			return null;
		}
		String stripped = value.strip();
		if (stripped.length() <= max) {
			return stripped;
		}
		return stripped.substring(0, max - 1) + "…";
	}
}
