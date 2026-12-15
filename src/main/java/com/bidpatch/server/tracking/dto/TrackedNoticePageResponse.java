package com.bidpatch.server.tracking.dto;

import java.util.List;

public record TrackedNoticePageResponse(List<TrackedNoticeResponse> items, String nextCursor) {}
