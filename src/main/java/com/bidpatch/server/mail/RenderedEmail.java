package com.bidpatch.server.mail;

import java.util.Objects;

/** 받는 사람이 정해지기 전의 렌더링된 메일 제목과 본문. */
public record RenderedEmail(String subject, String textBody, String htmlBody) {
	public RenderedEmail {
		Objects.requireNonNull(subject, "subject");
		Objects.requireNonNull(textBody, "textBody");
	}
}
