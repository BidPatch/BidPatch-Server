package com.bidpatch.server.mail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;

/**
 * 모든 BidPatch 메일이 함께 쓰는 HTML 틀({@code mail/layout.html}).
 * 로고는 {@link #LOGO_CID}로 본문에 인라인 첨부한다. 자리표시자는 한 번만 바꾸므로
 * 본문에 {@code {{…}}}가 들어 있어도 다시 치환되지 않는다. {@code content}만 HTML 조각이고 나머지 값은 이스케이프한다.
 */
public final class EmailLayout {

	public static final String LOGO_CID = "bidpatch-mark";
	public static final String LOGO_PATH = "mail/bidpatch-mark.png";
	private static final String LAYOUT_PATH = "mail/layout.html";
	private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([a-zA-Z]+)}}");
	private static final String LAYOUT = load();

	private EmailLayout() {
	}

	public enum Tone {
		BRAND("#efeaff", "#5b41c9"),
		WARNING("#fff1e6", "#a0480f"),
		URGENT("#ffe9ec", "#b32441");

		private final String background;
		private final String color;

		Tone(String background, String color) {
			this.background = background;
			this.color = color;
		}
	}

	public static String render(Tone tone, String badge, String title, String preheader, String contentHtml, String footer) {
		Map<String, String> values = Map.of(
				"title", NotificationEmailTemplates.escape(title),
				"preheader", NotificationEmailTemplates.escape(preheader),
				"badge", NotificationEmailTemplates.escape(badge),
				"badgeBackground", tone.background,
				"badgeColor", tone.color,
				"logoCid", LOGO_CID,
				"content", contentHtml == null ? "" : contentHtml,
				"footer", NotificationEmailTemplates.escape(footer)
		);
		Matcher matcher = PLACEHOLDER.matcher(LAYOUT);
		StringBuilder html = new StringBuilder(LAYOUT.length() + 2048);
		while (matcher.find()) {
			String value = values.get(matcher.group(1));
			matcher.appendReplacement(html, Matcher.quoteReplacement(value == null ? matcher.group() : value));
		}
		matcher.appendTail(html);
		return html.toString();
	}

	/** 메일 버튼. 링크가 없으면 빈 문자열. */
	public static String button(String label, String link) {
		if (link == null || link.isBlank()) {
			return "";
		}
		return "<table role=\"presentation\" cellspacing=\"0\" cellpadding=\"0\" border=\"0\" style=\"margin:24px 0 4px\">"
				+ "<tr><td style=\"border-radius:10px;background-color:#6b4fd8\">"
				+ "<a href=\"" + NotificationEmailTemplates.escape(link) + "\" style=\"display:inline-block;padding:12px 22px;"
				+ "color:#ffffff;font-size:15px;font-weight:700;text-decoration:none;border-radius:10px\">"
				+ NotificationEmailTemplates.escape(label) + "</a></td></tr></table>";
	}

	private static String load() {
		try (InputStream input = new ClassPathResource(LAYOUT_PATH).getInputStream()) {
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException exception) {
			throw new UncheckedIOException("메일 틀을 읽지 못했습니다: " + LAYOUT_PATH, exception);
		}
	}
}
