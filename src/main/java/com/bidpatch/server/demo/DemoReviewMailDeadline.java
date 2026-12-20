package com.bidpatch.server.demo;

import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.notification.service.AutoReviewEmailService;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 과거 공고의 모의 보완 메일에만 적용한다. 원본 마감, 발송 시계와 취소 유예는 바꾸지 않는다. */
@Component
@Profile("demo & !prod")
@ConditionalOnProperty(name = "bidpatch.demo.replay-review-mail", havingValue = "true")
public class DemoReviewMailDeadline implements AutoReviewEmailService.ReplayDeadline {
	private final Instant reference;
	private final Set<String> targets;
	private final EmailSender sender;

	public DemoReviewMailDeadline(
			DemoReplayPolicy replay,
			EmailSender sender,
			@Value("${bidpatch.demo.revision-caps:}") String initialCaps,
			@Value("${bidpatch.mail.enabled:false}") boolean smtpEnabled
	) {
		this.reference = replay.statusReferenceTime();
		this.sender = sender;
		// 정정을 확인할 때 상한을 해제하므로 시연 대상을 최초 설정에서 가져온다.
		this.targets = smtpEnabled ? Set.of() : Set.copyOf(DemoReplayPolicy.parseCaps(initialCaps).keySet());
	}

	@Override
	public Instant forDraft(String noticeNumber, Instant bidDeadline, Instant createdAt) {
		if (reference == null || sender.isLive() || !targets.contains(noticeNumber)
				|| bidDeadline.isAfter(createdAt) || !bidDeadline.isAfter(reference)) {
			return bidDeadline;
		}
		// 승인과 발송 때 다시 계산해도 만료 시각이 밀리지 않게 알림 생성 시각을 기준으로 한다.
		// EmailOutbox는 이 시각과 생성 후 24시간 중 더 이른 시각에 초안을 만료시킨다.
		return createdAt.plus(Duration.between(reference, bidDeadline));
	}
}
