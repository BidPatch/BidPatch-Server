package com.bidpatch.server.tracking.dto;

import java.util.List;

public record NoticeVersionPageResponse(List<NoticeVersionResponse> items, String nextCursor) {}
