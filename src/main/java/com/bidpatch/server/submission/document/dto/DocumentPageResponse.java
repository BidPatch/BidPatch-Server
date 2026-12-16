package com.bidpatch.server.submission.document.dto;

import java.util.List;

public record DocumentPageResponse(List<DocumentResponse> items, String nextCursor) {}
