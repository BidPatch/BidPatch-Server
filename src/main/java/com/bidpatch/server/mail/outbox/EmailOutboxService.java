package com.bidpatch.server.mail.outbox;

import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Instant;
import java.util.Optional;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 메일을 대기열에 넣는다. 인앱 알림을 저장하는 트랜잭션 안에서 불러, 알림과 메일 행이 함께 커밋되게 한다.
 */
@Service
@DependsOn("emailOutboxSchemaMigration")
public class EmailOutboxService {

	private final EmailOutboxRepository outboxRepository;
	private final UserRepository userRepository;
	private final EmailSender emailSender;

	public EmailOutboxService(EmailOutboxRepository outboxRepository, UserRepository userRepository,
			EmailSender emailSender) {
		this.outboxRepository = outboxRepository;
		this.userRepository = userRepository;
		this.emailSender = emailSender;
	}

	/**
	 * 받는 사람이 이메일 인증을 마쳤고 이메일 알림을 켰을 때만 행을 만든다.
	 *
	 * @return 만든 행. 조건이 맞지 않거나 같은 {@code dedupKey}가 이미 있으면 비어 있다.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<EmailOutbox> enqueue(EmailOutboxRequest request, Instant now) {
		Optional<User> recipient = userRepository.findById(request.userId());
		if (recipient.isEmpty() || !canReceive(recipient.get())) {
			return Optional.empty();
		}
		if (outboxRepository.existsByDedupKey(request.dedupKey())) {
			return Optional.empty();
		}
		EmailOutbox outbox = new EmailOutbox(
				request.userId(),
				request.trackedNoticeId(),
				request.notificationId(),
				request.templateCode(),
				request.dedupKey(),
				recipient.get().getEmail(),
				request.subject(),
				request.textBody(),
				request.htmlBody(),
				request.expiresAt(),
				!emailSender.isLive(),
				now
		);
		return Optional.of(outboxRepository.saveAndFlush(outbox));
	}

	@Transactional
	public void expireDrafts(Instant now, int limit) {
		for (EmailOutbox draft : outboxRepository.lockExpiredDrafts(now, limit)) {
			String reason = draft.getStatus() == EmailOutbox.Status.WAITING_APPROVAL
					? "EXPIRED" : "MISSING_APPROVAL";
			draft.markSkipped(now, reason);
		}
	}

	public static boolean canReceive(User user) {
		return user.getEmailVerifiedAt() != null && user.isEmailNotificationsEnabled();
	}
}
