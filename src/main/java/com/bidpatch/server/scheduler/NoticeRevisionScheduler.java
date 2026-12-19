package com.bidpatch.server.scheduler;

import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Checks every actively tracked notice for corrections once an hour. */
@Component
class NoticeRevisionScheduler {

	private final NoticeRevisionMonitorService noticeRevisionMonitorService;

	NoticeRevisionScheduler(NoticeRevisionMonitorService noticeRevisionMonitorService) {
		this.noticeRevisionMonitorService = noticeRevisionMonitorService;
	}

	@Scheduled(cron = "${bidpatch.revision-monitor.cron:0 0 * * * *}", zone = "Asia/Seoul")
	void checkTrackedNotices() {
		noticeRevisionMonitorService.runHourlyCheck();
	}
}
