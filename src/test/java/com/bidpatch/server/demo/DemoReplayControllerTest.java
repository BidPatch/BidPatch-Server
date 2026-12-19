package com.bidpatch.server.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bidpatch.server.demo.DemoReplayController.RevisionCapRequest;
import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService;
import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService.CheckOutcome;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.dto.UserSummary;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DemoReplayControllerTest {

	private static final String NUMBER = "R26BK01799561";
	private static final UserSummary USER = new UserSummary("7", "데모", "demo@bidpatch.test", null, false);

	private final DemoReplayPolicy policy = new DemoReplayPolicy("2026-11-10T00:00:00+09:00", NUMBER + "=000");
	private final NoticeRepository notices = mock(NoticeRepository.class);
	private final TrackedNoticeRepository tracked = mock(TrackedNoticeRepository.class);
	private final NoticeRevisionMonitorService monitor = mock(NoticeRevisionMonitorService.class);
	private final DemoReplayController controller = new DemoReplayController(policy, notices, tracked, monitor);

	@Test
	void releasesAndRestoresTheCap() {
		assertEquals(Map.of(), controller.release(USER, NUMBER).getBody().revisionCaps());
		assertEquals(Map.of(NUMBER, "000"),
				controller.holdAt(USER, NUMBER, new RevisionCapRequest("0")).getBody().revisionCaps());
		ApplicationException invalid = assertThrows(ApplicationException.class,
				() -> controller.holdAt(USER, NUMBER, new RevisionCapRequest(null)));
		assertEquals(ErrorCode.INVALID_REQUEST, invalid.getErrorCode());
	}

	@Test
	void checksOnlyANoticeTheUserStillTracks() {
		Notice notice = mock(Notice.class);
		when(notice.getId()).thenReturn(11L);
		when(notices.findByNoticeNumber(NUMBER)).thenReturn(Optional.of(notice));
		when(tracked.findByUserIdAndNoticeId(7L, 11L))
				.thenReturn(Optional.of(new TrackedNotice(7L, 11L, Instant.EPOCH, Instant.EPOCH)));

		ApplicationException untracked = assertThrows(ApplicationException.class, () -> controller.checkNow(USER, NUMBER));
		assertEquals(ErrorCode.RESOURCE_NOT_FOUND, untracked.getErrorCode());
		verifyNoInteractions(monitor);

		when(tracked.findByUserIdAndNoticeId(7L, 11L))
				.thenReturn(Optional.of(new TrackedNotice(7L, 11L, Instant.EPOCH, null)));
		when(monitor.checkNotice(11L)).thenReturn(CheckOutcome.NEW_VERSION_SAVED);

		assertEquals(CheckOutcome.NEW_VERSION_SAVED, controller.checkNow(USER, NUMBER).getBody().outcome());
		verify(monitor).checkNotice(11L);
	}
}
