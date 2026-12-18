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
		String html = """
				<div style="font-family:sans-serif;line-height:1.6;color:#1f2937">
				<p>BidPatch 회원가입 이메일 인증코드입니다.</p>
				<p style="font-size:28px;font-weight:700;letter-spacing:6px;margin:16px 0">%s</p>
				<p>가입 화면에 위 6자리 코드를 입력해 주세요. 코드는 %d분 동안 유효합니다.</p>
				<p style="color:#6b7280;font-size:13px">본인이 요청하지 않았다면 이 메일을 무시해 주세요.</p>
				</div>
				""".formatted(code, minutes);
		return new EmailMessage(to, subject, text, html);
	}
}
