package com.bidpatch.server.tracking.imports.dto;

import java.util.List;

public record CreateNoticeImportRequest(List<NoticeImportCandidateRequest> candidates) {}
