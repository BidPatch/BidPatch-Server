package com.bidpatch.server.notice.version.domain;

public record NoticeEvidence(Long noticeVersionId, Long attachmentId, String location, String excerpt) {
}
