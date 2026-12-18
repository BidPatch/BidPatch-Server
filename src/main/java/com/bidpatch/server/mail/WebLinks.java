package com.bidpatch.server.mail;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** 메일 버튼이 가리킬 웹 주소. 웹 클라이언트의 해시 경로(`#/detail?id=…&tab=…`)를 만든다. */
@Component
public class WebLinks {

	private final String baseUrl;

	public WebLinks(@Value("${bidpatch.web.base-url:}") String baseUrl, Environment environment) {
		String normalized = baseUrl == null ? "" : baseUrl.strip().replaceAll("/+$", "");
		if (normalized.isEmpty() && environment.acceptsProfiles(Profiles.of("prod"))) {
			throw new IllegalStateException("bidpatch.web.base-url(BIDPATCH_WEB_BASE_URL)을 설정해야 합니다.");
		}
		this.baseUrl = normalized;
	}

	/** 기준 주소가 없으면 {@code null}을 돌려준다(메일에 버튼을 넣지 않음). */
	public String noticeDetail(Long trackedNoticeId, String tab) {
		if (baseUrl.isEmpty() || trackedNoticeId == null) {
			return null;
		}
		return baseUrl + "/#/detail?id=" + trackedNoticeId + "&tab=" + tab;
	}
}
