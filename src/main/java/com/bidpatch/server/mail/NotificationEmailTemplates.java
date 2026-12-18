package com.bidpatch.server.mail;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 인앱 알림과 함께 보내는 메일 본문. 업로드 서류 원문과 근거 발췌문은 넣지 않는다.
 * 모든 값은 HTML 이스케이프한다. {@code link}가 비어 있으면 버튼을 넣지 않는다.
 */
public final class NotificationEmailTemplates {

	static final int TITLE_LIMIT = 40;
	static final int MAX_CHANGES = 5;
	static final int MAX_ITEMS = 10;
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter DUE_FORMAT =
			DateTimeFormatter.ofPattern("M월 d일(E) HH:mm", Locale.KOREAN).withZone(KST);
	private static final String FOOTER = "이 메일은 BidPatch에서 추적 중인 공고 알림입니다. "
			+ "웹의 내 계정 메뉴에서 이메일 알림을 끌 수 있습니다.";

	private NotificationEmailTemplates() {
	}

	public record ChangeLine(String categoryLabel, String summary) {}

	public record ReviewLine(String title, String statusLabel, String nextAction) {}

	public record RevisionReady(
			String noticeTitle,
			String noticeNumber,
			String officialRevision,
			int changeCount,
			List<ChangeLine> changes,
			boolean autoReviewStarted,
			String link
	) {}

	public record AutoReviewActionRequired(
			String noticeTitle,
			String noticeNumber,
			int needsUpdate,
			int missing,
			int needsConfirmation,
			int satisfied,
			List<ReviewLine> items,
			String link
	) {}

	public static RenderedEmail revisionReady(RevisionReady mail) {
		String revision = blank(mail.officialRevision()) ? "" : "(" + mail.officialRevision().strip() + ")";
		String subject = "[BidPatch] 정정공고" + revision + " 반영 · " + shorten(mail.noticeTitle(), TITLE_LIMIT);
		StringBuilder text = new StringBuilder();
		StringBuilder html = new StringBuilder();
		String heading = "추적 중인 공고에 정정공고" + revision + "가 반영되었습니다.";
		text.append(heading).append("\n\n");
		html.append(open()).append(p(heading));
		appendNotice(text, html, mail.noticeTitle(), mail.noticeNumber());
		text.append("변경 ").append(mail.changeCount()).append("건\n");
		html.append(p("변경 " + mail.changeCount() + "건"));
		List<ChangeLine> shown = mail.changes() == null ? List.of() : mail.changes().stream().limit(MAX_CHANGES).toList();
		if (!shown.isEmpty()) {
			html.append("<ul style=\"padding-left:20px;margin:8px 0\">");
			for (ChangeLine line : shown) {
				String entry = "[" + line.categoryLabel() + "] " + nullToEmpty(line.summary()).strip();
				text.append("- ").append(entry).append('\n');
				html.append("<li>").append(escape(entry)).append("</li>");
			}
			html.append("</ul>");
			int more = mail.changeCount() - shown.size();
			if (more > 0) {
				text.append("외 ").append(more).append("건\n");
				html.append(p("외 " + more + "건"));
			}
		}
		if (mail.autoReviewStarted()) {
			String review = "올려 둔 서류를 다시 검토하고 있어요. 보완할 부분이 있으면 메일로 알려 드릴게요.";
			text.append('\n').append(review).append('\n');
			html.append(p(review));
		}
		appendLink(text, html, "정정 내용 확인하기", mail.link());
		return finish(subject, text, html);
	}

	public static RenderedEmail autoReviewActionRequired(AutoReviewActionRequired mail) {
		int actionCount = mail.needsUpdate() + mail.missing();
		String subject = "[BidPatch] 정정 후 서류 보완 필요 " + actionCount + "건 · "
				+ shorten(mail.noticeTitle(), TITLE_LIMIT);
		StringBuilder text = new StringBuilder();
		StringBuilder html = new StringBuilder();
		String heading = "정정공고에 맞춰 올려 둔 서류를 다시 검토했고, 보완이 필요한 항목이 있습니다.";
		text.append(heading).append("\n\n");
		html.append(open()).append(p(heading));
		appendNotice(text, html, mail.noticeTitle(), mail.noticeNumber());
		String counts = "보완 필요 " + mail.needsUpdate() + "건 · 미확인 " + mail.missing() + "건 · 확인 필요 "
				+ mail.needsConfirmation() + "건 · 충족 " + mail.satisfied() + "건";
		text.append(counts).append('\n');
		html.append(p(counts));
		List<ReviewLine> shown = mail.items() == null ? List.of() : mail.items().stream().limit(MAX_ITEMS).toList();
		if (!shown.isEmpty()) {
			html.append("<ul style=\"padding-left:20px;margin:8px 0\">");
			for (ReviewLine line : shown) {
				String entry = "[" + line.statusLabel() + "] " + nullToEmpty(line.title()).strip();
				text.append("- ").append(entry).append('\n');
				html.append("<li>").append(escape(entry));
				if (!blank(line.nextAction())) {
					text.append("  다음 조치: ").append(line.nextAction().strip()).append('\n');
					html.append("<br><span style=\"color:#4b5563\">다음 조치: ")
							.append(escape(line.nextAction().strip())).append("</span>");
				}
				html.append("</li>");
			}
			html.append("</ul>");
			int more = actionCount - shown.size();
			if (more > 0) {
				text.append("외 ").append(more).append("건\n");
				html.append(p("외 " + more + "건"));
			}
		}
		appendLink(text, html, "검토 결과 확인하기", mail.link());
		return finish(subject, text, html);
	}

	static String formatDue(Instant instant) {
		return DUE_FORMAT.format(instant);
	}

	static String shorten(String value, int limit) {
		String stripped = nullToEmpty(value).strip();
		if (stripped.codePointCount(0, stripped.length()) <= limit) {
			return stripped;
		}
		int end = stripped.offsetByCodePoints(0, limit);
		return stripped.substring(0, end) + "…";
	}

	static String escape(String value) {
		String source = nullToEmpty(value);
		StringBuilder escaped = new StringBuilder(source.length());
		for (int index = 0; index < source.length(); index++) {
			char character = source.charAt(index);
			switch (character) {
				case '&' -> escaped.append("&amp;");
				case '<' -> escaped.append("&lt;");
				case '>' -> escaped.append("&gt;");
				case '"' -> escaped.append("&quot;");
				case '\'' -> escaped.append("&#39;");
				default -> escaped.append(character);
			}
		}
		return escaped.toString();
	}

	static void appendNotice(StringBuilder text, StringBuilder html, String title, String noticeNumber) {
		String line = nullToEmpty(title).strip();
		if (!blank(noticeNumber)) {
			line = line + " (" + noticeNumber.strip() + ")";
		}
		text.append("공고: ").append(line).append('\n');
		html.append("<p style=\"font-weight:700;margin:12px 0 4px\">").append(escape(line)).append("</p>");
	}

	static void appendLink(StringBuilder text, StringBuilder html, String label, String link) {
		if (blank(link)) {
			return;
		}
		text.append('\n').append(label).append(": ").append(link).append('\n');
		html.append("<p style=\"margin:20px 0\"><a href=\"").append(escape(link))
				.append("\" style=\"display:inline-block;background:#6b4fd8;color:#ffffff;padding:10px 18px;"
						+ "border-radius:8px;text-decoration:none;font-weight:600\">")
				.append(escape(label)).append("</a></p>");
	}

	static RenderedEmail finish(String subject, StringBuilder text, StringBuilder html) {
		text.append("\n--\n").append(FOOTER).append('\n');
		html.append("<p style=\"color:#6b7280;font-size:12px;margin-top:24px\">").append(escape(FOOTER))
				.append("</p></div>");
		return new RenderedEmail(subject, text.toString(), html.toString());
	}

	static String open() {
		return "<div style=\"font-family:sans-serif;line-height:1.6;color:#1f2937;max-width:560px\">";
	}

	static String p(String value) {
		return "<p style=\"margin:4px 0\">" + escape(value) + "</p>";
	}

	static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	static String nullToEmpty(String value) {
		return value == null ? "" : value;
	}
}
