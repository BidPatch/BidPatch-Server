package com.bidpatch.server.notice.checklist.domain;

import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import java.util.List;

public record SubmissionUnit(UnitCode unitCode, String label, String applicability, List<NoticeEvidence> evidence) {
}
