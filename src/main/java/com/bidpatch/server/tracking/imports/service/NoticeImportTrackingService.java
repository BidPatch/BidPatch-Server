package com.bidpatch.server.tracking.imports.service;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem.Outcome;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class NoticeImportTrackingService {

	private final NoticeRepository noticeRepository;
	private final TrackedNoticeRepository trackedNoticeRepository;

	// The notice lock protects both the user tracking row and the collection decision.
	Notice trackNotice(Long userId, NoticeImportItem item, G2bNoticeSnapshot snapshot, Instant now) {
		Notice notice = noticeRepository.findByNumberForUpdate(snapshot.noticeNumber())
				.orElseGet(() -> noticeRepository.saveAndFlush(new Notice(snapshot.noticeNumber(),
						snapshot.route(), snapshot.status(), now, Notice.CollectionStatus.QUEUED, null, null)));
		TrackedNotice track = trackedNoticeRepository.findByUserIdAndNoticeId(userId, notice.getId()).orElse(null);
		Outcome outcome = Outcome.TRACKED;
		if (track == null) {
			track = trackedNoticeRepository.save(new TrackedNotice(userId, notice.getId(), now, null));
		} else if (track.getUntrackedAt() != null) {
			track.resumeTracking(now);
		} else if (!track.getId().equals(item.getTrackedNoticeId()) || item.getTrackingOutcome() == null) {
			outcome = Outcome.ALREADY_TRACKED;
		} else {
			outcome = item.getTrackingOutcome();
		}
		item.startTracking(track.getId(), outcome, snapshot.officialRevision());
		return notice;
	}
}
