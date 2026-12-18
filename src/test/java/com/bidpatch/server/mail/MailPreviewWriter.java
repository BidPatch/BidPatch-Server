package com.bidpatch.server.mail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class MailPreviewWriter {
	@Test
	@EnabledIfEnvironmentVariable(named = "MAIL_PREVIEW_DIR", matches = ".+")
	void write() throws Exception {
		Path dir = Path.of(System.getenv("MAIL_PREVIEW_DIR"));
		Files.createDirectories(dir);
		String logo = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(
				new org.springframework.core.io.ClassPathResource(EmailLayout.LOGO_PATH).getInputStream().readAllBytes());
		String link = "https://app.bidpatch.test/#/detail?id=1&tab=changes";
		List<String> pages = List.of(
				EmailTemplates.verificationCode("a@b.test", "042917", Duration.ofMinutes(10)).htmlBody(),
				NotificationEmailTemplates.revisionReady(new NotificationEmailTemplates.RevisionReady("공공 클라우드 운영 용역",
						"R26BK01900414", "001", 2, List.of(new NotificationEmailTemplates.ChangeLine("첨부 변경", "보안서약서 추가"),
						new NotificationEmailTemplates.ChangeLine("마감 변경", "입찰 마감 12월 20일 → 12월 22일")), true, link)).htmlBody(),
				NotificationEmailTemplates.autoReviewActionRequired(new NotificationEmailTemplates.AutoReviewActionRequired(
						"공공 클라우드 운영 용역", "R26BK01900414", 1, 1, 0, 5, List.of(
						new NotificationEmailTemplates.ReviewLine("실적증명서", "보완 필요", "최근 3년 실적 2건 이상 제출"),
						new NotificationEmailTemplates.ReviewLine("보안서약서", "미확인", null)), link)).htmlBody(),
				NotificationEmailTemplates.deadlineApproaching(new NotificationEmailTemplates.DeadlineApproaching(
						"공공 클라우드 운영 용역", "R26BK01900414", List.of(
						new NotificationEmailTemplates.DeadlineLine(Instant.parse("2026-12-19T08:00:00Z"), false, List.of(
								new NotificationEmailTemplates.DeadlineItemLine("제안서 제출", "검토 전", "전자우편", List.of("제안서", "요약서")))),
						new NotificationEmailTemplates.DeadlineLine(Instant.parse("2026-12-19T09:00:00Z"), true, List.of())),
						List.of("가격 입찰"), 1, false, link)).htmlBody());
		for (int index = 0; index < pages.size(); index++) {
			Files.writeString(dir.resolve("mail-" + index + ".html"), pages.get(index).replace("cid:" + EmailLayout.LOGO_CID, logo));
		}
	}
}
