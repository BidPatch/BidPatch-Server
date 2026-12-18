package com.bidpatch.server.mail.outbox;

import com.bidpatch.server.notification.domain.Notification;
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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 인앱 알림과 같은 트랜잭션에서 만들고 {@link EmailOutboxWorker}가 보내는 메일 한 통.
 * 본문은 넣을 때 렌더링해 저장하므로 보낼 때 공고·검토 데이터를 다시 읽지 않는다.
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
		PENDING, SENDING, SENT, FAILED, SKIPPED
	}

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
		this.expiresAt = expiresAt == null ? null : micros(expiresAt);
		this.status = Status.PENDING;
		this.attemptCount = 0;
		this.nextAttemptAt = created;
		this.createdAt = created;
		this.updatedAt = created;
	}

	void claim(Instant now, Instant lockUntil) {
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

	void markSkipped(Instant now, String reason) {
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
