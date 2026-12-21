package com.bidpatch.server.mail.outbox;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.repository.NotificationRepository;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** 통합 테스트와 업그레이드 테스트에서 동일한 검토 완료 이벤트를 실제 등록 경로로 전달한다. */
class AutoReviewFixture {

	@Autowired UserRepository users;
	@Autowired NoticeRepository notices;
	@Autowired NoticeVersionRepository versions;
	@Autowired TrackedNoticeRepository tracks;
	@Autowired ChecklistRepository checklists;
	@Autowired ChecklistItemRepository items;
	@Autowired DocumentRepository documents;
	@Autowired ReviewRepository reviews;
	@Autowired ReviewItemRepository results;
	@Autowired NotificationDispatchService dispatch;
	@Autowired NotificationRepository notifications;
	@Autowired JdbcTemplate jdbc;

	record Event(Long id, Long owner, Long notification, Long track, NoticeVersion version, Long review,
			Document document) {}

	User user(boolean verified, boolean enabled) {
		User user = new User("담당자", UUID.randomUUID() + "@example.test", "test-hash", verified ? Instant.now() : null);
		user.updateEmailNotifications(enabled);
		return users.saveAndFlush(user);
	}

	Event dispatchReview(ReviewItem.Status... statuses) {
		return dispatchReview(user(true, true), Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.MICROS),
				Review.TriggerSource.AUTO_REVISION,
				statuses);
	}

	Event dispatchReview(User user, Instant deadline, Review.TriggerSource trigger, ReviewItem.Status... statuses) {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		Notice notice = notices.saveAndFlush(new Notice("R26BK-M2-" + suffix, Notice.ProcurementRoute.SERVICE,
				Notice.Status.ACTIVE, now, Notice.CollectionStatus.READY, null, now));
		TrackedNotice tracked = tracks.saveAndFlush(new TrackedNotice(user.getId(), notice.getId(), now, null));
		NoticeVersion version = versions.saveAndFlush(new NoticeVersion(notice, 2, "001", "정정공고", "운영 용역",
				"조달청", "행정안전부", now.minusSeconds(60), deadline, "https://example.test",
				"notice.pdf", "a".repeat(64), "b".repeat(64), now));
		Checklist checklist = Checklist.queued(version, now);
		checklist.markReady(List.of(), now);
		checklists.saveAndFlush(checklist);
		Document document = upload(tracked.getId(), null);
		Review review = Review.queued(tracked.getId(), checklist.getId(),
				ReviewAnalysisService.documentSetHash(List.of(document)), trigger, now);
		review.markReady(now);
		reviews.saveAndFlush(review);
		for (int i = 0; i < statuses.length; i++) {
			ChecklistItem item = items.saveAndFlush(new ChecklistItem(checklist, null, i + 1, "요건 " + (i + 1),
					"필수", List.of(), "서명", null, "나라장터", List.of()));
			results.saveAndFlush(new ReviewItem(review, item.getId(), statuses[i], "판정 근거",
					"서명 " + (i + 1), List.of(), List.of()));
		}
		dispatch.notifyReviewReady(tracked.getId(), version.getId(), review.getId(), trigger, version.getTitle(), now);
		Long notification = notifications.findLatestIdByUserId(user.getId()).orElseThrow();
		Long rowId = jdbc.queryForList("select id from email_outbox where user_id = ? and notification_id = ?",
				Long.class, user.getId(), notification).stream().findFirst().orElse(null);
		return new Event(rowId, user.getId(), notification, tracked.getId(), version, review.getId(), document);
	}

	void notifyAgain(Event event) {
		dispatch.notifyReviewReady(event.track(), event.version().getId(), event.review(), Review.TriggerSource.AUTO_REVISION,
				event.version().getTitle(), Instant.now());
	}

	Document upload(Long track, Document previous) {
		String key = UUID.randomUUID().toString();
		return documents.saveAndFlush(new Document(track, previous, "제안서.pdf", "application/pdf",
				128L, key + ".pdf", key, "a".repeat(64), Instant.now(), null));
	}
}
