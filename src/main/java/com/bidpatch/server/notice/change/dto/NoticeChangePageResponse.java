package com.bidpatch.server.notice.change.dto;

import java.util.List;

public record NoticeChangePageResponse(List<NoticeChangeResponse> items, String nextCursor) {
}
