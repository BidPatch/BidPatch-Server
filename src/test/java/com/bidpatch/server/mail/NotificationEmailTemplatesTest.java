package com.bidpatch.server.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class NotificationEmailTemplatesTest {

	@Test
	void revisionMailEscapesHtmlLimitsChangesAndShortensTitle() {
		List<NotificationEmailTemplates.ChangeLine> changes = IntStream.rangeClosed(1, 7)
				.mapToObj(index -> new NotificationEmailTemplates.ChangeLine("요건 변경", "변경 <" + index + ">"))
				.toList();
		String longTitle = "가".repeat(45);
		RenderedEmail mail = NotificationEmailTemplates.revisionReady(new NotificationEmailTemplates.RevisionReady(
				longTitle, "R26BK0001", "002", 7, changes, false, "https://app.test/#/detail?id=1&tab=changes"));

		assertThat(mail.subject()).isEqualTo("[BidPatch] 정정공고(002) 반영 · " + "가".repeat(40) + "…");
		assertThat(mail.textBody()).contains("변경 7건", "- [요건 변경] 변경 <5>", "외 2건", "(R26BK0001)")
				.doesNotContain("변경 <6>").doesNotContain("다시 검토하고 있어요");
		assertThat(mail.htmlBody()).contains("변경 &lt;1&gt;", "href=\"https://app.test/#/detail?id=1&amp;tab=changes\"")
				.doesNotContain("변경 <1>");
		assertThat(mail.textBody()).contains("이메일 알림을 끌 수 있습니다");
	}

	@Test
	void omitsButtonWithoutLinkAndRevisionParenthesesWithoutRevision() {
		RenderedEmail mail = NotificationEmailTemplates.revisionReady(new NotificationEmailTemplates.RevisionReady(
				"공고", null, " ", 0, List.of(), true, null));

		assertThat(mail.subject()).isEqualTo("[BidPatch] 정정공고 반영 · 공고");
		assertThat(mail.textBody()).contains("다시 검토하고 있어요").doesNotContain("확인하기");
		assertThat(mail.htmlBody()).doesNotContain("<a ");
	}

	@Test
	void actionRequiredMailListsGapsWithNextActions() {
		RenderedEmail mail = NotificationEmailTemplates.autoReviewActionRequired(
				new NotificationEmailTemplates.AutoReviewActionRequired("공고", null, 1, 1, 2, 3, List.of(
						new NotificationEmailTemplates.ReviewLine("실적증명서", "보완 필요", "2건 이상 제출"),
						new NotificationEmailTemplates.ReviewLine("보안서약서", "미확인", null)), "https://app.test/x"));

		assertThat(mail.subject()).isEqualTo("[BidPatch] 정정 후 서류 보완 필요 2건 · 공고");
		assertThat(mail.textBody()).contains("보완 필요 1건 · 미확인 1건 · 확인 필요 2건 · 충족 3건",
				"- [보완 필요] 실적증명서\n  다음 조치: 2건 이상 제출", "- [미확인] 보안서약서\n");
	}

	@Test
	void webLinksBuildHashRoutesAndRequireBaseUrlInProd() {
		WebLinks links = new WebLinks("https://app.test//", new MockEnvironment());
		assertThat(links.noticeDetail(5L, "submission")).isEqualTo("https://app.test/#/detail?id=5&tab=submission");
		assertThat(new WebLinks("", new MockEnvironment()).noticeDetail(5L, "changes")).isNull();

		MockEnvironment prod = new MockEnvironment();
		prod.setActiveProfiles("prod");
		assertThatThrownBy(() -> new WebLinks(" ", prod)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void formatsDueTimeInKoreanStandardTime() {
		assertThat(NotificationEmailTemplates.formatDue(Instant.parse("2026-12-20T08:00:00Z")))
				.isEqualTo("12월 20일(일) 17:00");
	}
}
