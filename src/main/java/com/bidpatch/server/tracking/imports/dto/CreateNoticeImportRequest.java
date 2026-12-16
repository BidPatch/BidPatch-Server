package com.bidpatch.server.tracking.imports.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateNoticeImportRequest(
		@NotEmpty @Size(max = MAX_CANDIDATES) List<@NotNull @Valid NoticeImportCandidateRequest> candidates
) {
	public static final int MAX_CANDIDATES = 100;
}
