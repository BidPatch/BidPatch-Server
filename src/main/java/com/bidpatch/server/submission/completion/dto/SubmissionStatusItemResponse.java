package com.bidpatch.server.submission.completion.dto;

import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import java.time.Instant;

public record SubmissionStatusItemResponse(
		UnitCode unitCode,
		String label,
		String applicability,
		boolean markedSubmitted,
		SubmissionMarkSource markSource,
		Instant markedAt
) {

	public static SubmissionStatusItemResponse from(SubmissionUnit unit, SubmissionMark mark) {
		if (mark != null) {
			return new SubmissionStatusItemResponse(
					unit.unitCode(),
					unit.label(),
					unit.applicability(),
					true,
					SubmissionMarkSource.USER_REPORTED,
					mark.getMarkedAt()
			);
		}
		return new SubmissionStatusItemResponse(
				unit.unitCode(),
				unit.label(),
				unit.applicability(),
				false,
				null,
				null
		);
	}
}
