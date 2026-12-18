package com.bidpatch.server.mail;

import java.time.Duration;

public final class EmailTemplates {

	private EmailTemplates() {
	}

	public static EmailMessage verificationCode(String to, String code, Duration ttl) {
		long minutes = ttl.toMinutes();
		String subject = "[BidPatch] 이메일 인증코드 " + code;
		String text = """
				BidPatch 회원가입 이메일 인증코드입니다.

				인증코드: %s

				가입 화면에 위 6자리 코드를 입력해 주세요. 코드는 %d분 동안 유효합니다.
				본인이 요청하지 않았다면 이 메일을 무시해 주세요.
				""".formatted(code, minutes);
		String content = "<p style=\"margin:0\">가입 화면에 아래 6자리 코드를 입력해 주세요.</p>"
				+ "<div style=\"margin:20px 0;padding:18px 0;background-color:#f7f5ff;border:1px solid #e4e0f5;"
				+ "border-radius:12px;text-align:center;color:#2b2457;font-size:32px;font-weight:800;letter-spacing:10px;"
				+ "font-family:'SFMono-Regular',Menlo,Consolas,monospace\">" + code + "</div>"
				+ "<p style=\"margin:0\">코드는 <b>" + minutes + "분</b> 동안 유효합니다.</p>";
		String html = EmailLayout.render(EmailLayout.Tone.BRAND, "회원가입 인증", "이메일 인증코드를 확인해 주세요",
				"BidPatch 인증코드 " + code + " · " + minutes + "분 동안 유효합니다.", content,
				"본인이 요청하지 않았다면 이 메일을 무시해 주세요. 다른 사람에게 코드를 알려 주지 마세요.");
		return new EmailMessage(to, subject, text, html);
	}
}
