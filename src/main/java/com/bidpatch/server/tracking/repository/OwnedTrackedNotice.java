package com.bidpatch.server.tracking.repository;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.tracking.domain.TrackedNotice;

public record OwnedTrackedNotice(TrackedNotice trackedNotice, Notice notice) {}
