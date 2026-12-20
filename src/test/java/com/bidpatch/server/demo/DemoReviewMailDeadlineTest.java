package com.bidpatch.server.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.outbox.EmailOutbox;
import com.bidpatch.server.notification.domain.NotificationType;
import com.bidpatch.server.notification.service.AutoReviewEmailService.ReplayDeadline;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DemoReviewMailDeadlineTest {
	private static final String NUMBER = "R26BK01767164";
	private static final String CAPS = NUMBER + "=000";
	private static final Instant REFERENCE = Instant.parse("2026-10-15T00:00:00Z");
	private static final Instant CREATED = Instant.parse("2026-12-19T03:00:00Z");
	private static final Instant BID_DEADLINE = REFERENCE.plus(Duration.ofDays(12));
	private final DemoReplayPolicy replay = new DemoReplayPolicy(REFERENCE.toString(), CAPS);
	private final EmailSender simulated = message -> { throw new AssertionError("Unexpected send"); };
	private final DemoReviewMailDeadline policy = new DemoReviewMailDeadline(replay, simulated, CAPS, false);

	@Test
	void onlyExplicitlyEnabledDemoLoadsPolicy() {
		var runner = new ApplicationContextRunner()
				.withUserConfiguration(DemoReplayPolicy.class, DemoReviewMailDeadline.class)
				.withBean(EmailSender.class, () -> simulated);
		String flag = "bidpatch.demo.replay-review-mail=true";
		runner.withPropertyValues(flag)
				.run(ctx -> assertTrue(ctx.getBeansOfType(ReplayDeadline.class).isEmpty()));
		runner.withPropertyValues("spring.profiles.active=demo")
				.run(ctx -> assertTrue(ctx.getBeansOfType(ReplayDeadline.class).isEmpty()));
		runner.withPropertyValues("spring.profiles.active=demo,prod", flag)
				.run(ctx -> assertTrue(ctx.getBeansOfType(ReplayDeadline.class).isEmpty()));
		runner.withPropertyValues("spring.profiles.active=demo", flag)
				.run(ctx -> assertEquals(1, ctx.getBeansOfType(ReplayDeadline.class).size()));
	}

	@Test
	void targetRemainsAfterCapReleaseWithoutExtendingShortDeadline() {
		assertTrue(replay.release(NUMBER));
		Instant deadline = REFERENCE.plusSeconds(90);
		Instant expiry = policy.forDraft(NUMBER, deadline, CREATED);
		assertEquals(CREATED.plusSeconds(90), expiry);
		EmailOutbox row = draft(expiry);
		assertTrue(row.allowedActions(CREATED.plusSeconds(89)).contains(EmailOutbox.Action.REJECT));
		assertTrue(row.allowedActions(CREATED.plusSeconds(90)).isEmpty());
	}

	@Test
	void outboxKeepsRealExpiryAndThirtySecondCancellation() {
		EmailOutbox row = draft(policy.forDraft(NUMBER, BID_DEADLINE, CREATED));
		assertEquals(CREATED.plus(Duration.ofHours(24)), row.getExpiresAt());
		Instant approved = CREATED.plusSeconds(12);
		assertTrue(row.decide(EmailOutbox.Action.APPROVE, row.getRevision(), approved));
		assertEquals(approved.plusSeconds(30), row.cancelUntil());
		assertTrue(row.allowedActions(approved.plusSeconds(29)).contains(EmailOutbox.Action.CANCEL));
		assertTrue(row.allowedActions(approved.plusSeconds(30)).isEmpty());
	}

	@Test
	void doesNotReopenOtherNoticesOrOnesAlreadyClosedAtReplayTime() {
		assertEquals(BID_DEADLINE, policy.forDraft("R26BK01767165", BID_DEADLINE, CREATED));
		for (Instant deadline : new Instant[] {REFERENCE.minusSeconds(1), REFERENCE, CREATED.plusSeconds(1)}) {
			assertEquals(deadline, policy.forDraft(NUMBER, deadline, CREATED));
		}
		var missing = new DemoReviewMailDeadline(new DemoReplayPolicy("", CAPS), simulated, CAPS, false);
		assertEquals(BID_DEADLINE, missing.forDraft(NUMBER, BID_DEADLINE, CREATED));
	}

	@Test
	void smtpSettingOrLiveSenderAlwaysKeepsRealDeadline() {
		EmailSender live = mock(EmailSender.class);
		when(live.isLive()).thenReturn(true);
		var active = new DemoReviewMailDeadline(replay, live, CAPS, false);
		var enabled = new DemoReviewMailDeadline(replay, simulated, CAPS, true);
		assertEquals(BID_DEADLINE, active.forDraft(NUMBER, BID_DEADLINE, CREATED));
		assertEquals(BID_DEADLINE, enabled.forDraft(NUMBER, BID_DEADLINE, CREATED));
	}

	private static EmailOutbox draft(Instant expiresAt) {
		return new EmailOutbox(1L, 2L, 3L, NotificationType.AUTO_REVIEW_ACTION_REQUIRED.name(),
				"demo", "owner@example.test", "제목", "내용", null, expiresAt, true, CREATED);
	}
}
