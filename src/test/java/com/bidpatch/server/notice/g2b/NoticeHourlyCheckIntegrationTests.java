package com.bidpatch.server.notice.g2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.cp9.Cp9Containers;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** Exercise the scheduler's batch entry point with committed rows and the actual target query. */
@Import(Cp9Procurement.class)
@SpringBootTest(properties = "bidpatch.revision-monitor.enabled=true")
class NoticeHourlyCheckIntegrationTests extends Cp9Containers {
	@Autowired NoticeRevisionMonitorService monitor;
	@Autowired Cp9Procurement procurement;
	@Autowired NoticeRepository notices;
	@Autowired TrackedNoticeRepository trackers;
	@Autowired UserRepository users;
	@Autowired NoticeVersionRepository versions;
	@Autowired NoticeChangeRepository changes;
	@Autowired AnalysisAttemptRepository attempts;

	@Test
	void checksSharedTargetOnceAndStopsWhenTheLastTrackerLeaves() {
		Instant now = Instant.now();
		Long first = users.saveAndFlush(new User("담당자 A", "hourly-a@cp9.example", "test-hash")).getId();
		Long second = users.saveAndFlush(new User("담당자 B", "hourly-b@cp9.example", "test-hash")).getId();
		Long shared = notice(Cp9Procurement.NUMBER, Notice.Status.UNKNOWN, Notice.CollectionStatus.QUEUED);
		Long ended = notice("R99BK00000010", Notice.Status.ENDED, Notice.CollectionStatus.READY);
		Long collecting = notice("R99BK00000011", Notice.Status.ACTIVE, Notice.CollectionStatus.RUNNING);
		Long untracked = notice("R99BK00000012", Notice.Status.ACTIVE, Notice.CollectionStatus.READY);
		TrackedNotice a = trackers.saveAndFlush(new TrackedNotice(first, shared, now, null));
		TrackedNotice b = trackers.saveAndFlush(new TrackedNotice(second, shared, now, null));
		trackers.saveAllAndFlush(List.of(
				new TrackedNotice(first, ended, now, null),
				new TrackedNotice(first, collecting, now, null),
				new TrackedNotice(first, untracked, now.minusSeconds(60), now)));

		// The fixture rejects any lookup for a different notice number.
		monitor.runHourlyCheck();
		assertThat(procurement.lookups.get()).isOne();
		assertThat(procurement.downloads.get()).isOne();
		assertThat(notices.findById(shared).orElseThrow().getStatus()).isEqualTo(Notice.Status.ACTIVE);
		NoticeVersion v1 = versions.findFirstByNotice_IdOrderByVersionNumberDesc(shared).orElseThrow();
		assertThat(v1.getOfficialRevision()).isEqualTo("000");
		assertThat(attempts.count()).isOne();

		a.untrack(Instant.now());
		trackers.saveAndFlush(a);
		procurement.advance();
		monitor.runHourlyCheck();
		assertThat(procurement.lookups.get()).isEqualTo(2);
		assertThat(procurement.downloads.get()).isEqualTo(2);
		NoticeVersion v2 = versions.findFirstByNotice_IdOrderByVersionNumberDesc(shared).orElseThrow();
		assertThat(v2.getOfficialRevision()).isEqualTo("001");
		NoticeChange correction = changes.findByNoticeIdAndToVersionId(shared, v2.getId()).orElseThrow();
		assertThat(correction.getFromVersion().getId()).isEqualTo(v1.getId());
		assertThat(attempts.findFirstByNoticeChangeIdOrderByAttemptNumberDesc(correction.getId())
				.orElseThrow().getStatus()).isEqualTo(AnalysisAttempt.Status.QUEUED);

		// Same metadata inside the verification window. A lookup still occurs without another download.
		monitor.runHourlyCheck();
		assertThat(procurement.lookups.get()).isEqualTo(3);
		b.untrack(Instant.now());
		trackers.saveAndFlush(b);
		monitor.runHourlyCheck();
		assertThat(procurement.lookups.get()).isEqualTo(3);
		assertThat(procurement.downloads.get()).isEqualTo(2);
		assertThat(versions.count()).isEqualTo(2);
		assertThat(changes.count()).isOne();
		assertThat(attempts.count()).isEqualTo(2);
	}

	private Long notice(String number, Notice.Status status, Notice.CollectionStatus collection) {
		return notices.saveAndFlush(new Notice(number, Notice.ProcurementRoute.SERVICE, status,
				null, collection, null, null)).getId();
	}
}
