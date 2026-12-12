package com.bidpatch.server.submission.completion.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public record SubmissionMarkId(@Column(name = "tracked_notice_id") Long trackedNoticeId, @Column(name = "official_revision", length = 16) String officialRevision, @Column(name = "unit_code", length = 32) String unitCode) {
}
