package com.bidpatch.server.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.domain.ReviewItem;
import com.bidpatch.server.submission.review.repository.ReviewItemRepository;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"BIDPATCH_WEB_ORIGIN=https://bidpatch.test",
		"bidpatch.analysis.poll-delay-ms=600000",
		"bidpatch.revision-monitor.enabled=false"
})
class NotificationApiTests {

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@DynamicPropertySource
	static void dynamicProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
	}

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	int port;

	@Autowired
	ObjectMapper json;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	StringRedisTemplate redisTemplate;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	UserRepository userRepository;

	@Autowired
	NoticeRepository noticeRepository;

	@Autowired
	NoticeVersionRepository noticeVersionRepository;

	@Autowired
	ChecklistRepository checklistRepository;

	@Autowired
	ChecklistItemRepository checklistItemRepository;

	@Autowired
	TrackedNoticeRepository trackedNoticeRepository;

	@Autowired
	ReviewRepository reviewRepository;

	@Autowired
	ReviewItemRepository reviewItemRepository;

	@Autowired
	NotificationDispatchService notificationDispatchService;

	@Autowired
	TransactionTemplate transactionTemplate;

	@Test
	void supportsNotificationListingUnreadCountPaginationReadAndOwnerIsolation() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			String suffix = UUID.randomUUID().toString().substring(0, 8);
			User owner = saveUser("알림 소유자", "notif-owner-" + suffix + "@bidpatch.test", "Password123!");
			User other = saveUser("타 사용자", "notif-other-" + suffix + "@bidpatch.test", "Password123!");
			userIds.add(owner.getId());
			userIds.add(other.getId());

			Instant now = Instant.now();
			Notice notice = noticeRepository.saveAndFlush(new Notice(
					"R26BK-NTF-" + suffix,
					Notice.ProcurementRoute.SERVICE,
					Notice.Status.ACTIVE,
					now,
					Notice.CollectionStatus.READY,
					null,
					now
			));
			noticeIds.add(notice.getId());
			NoticeVersion version = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					notice, 2, "001", "정정공고", "공공 클라우드 운영 용역",
					"조달청", "행정안전부", now.minusSeconds(3600), now.plusSeconds(86400),
					"https://www.g2b.go.kr/v2", "g2b/v2.pdf", "a".repeat(64), "b".repeat(64), now
			));
			Checklist checklist = checklistRepository.saveAndFlush(Checklist.queued(version, now));
			ChecklistItem item = checklistItemRepository.saveAndFlush(new ChecklistItem(
					checklist, null, 1, "실적증명서", "필수", List.of("실적증명서"), "2건 이상", null, "나라장터",
					List.of(new NoticeEvidence(version.getId(), null, "3쪽", "실적 2건"))
			));
			transactionTemplate.executeWithoutResult(status -> {
				Checklist managed = checklistRepository.findById(checklist.getId()).orElseThrow();
				managed.markReady(List.of(), now);
			});

			TrackedNotice tracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), notice.getId(), now, null));

			Review autoReview = reviewRepository.saveAndFlush(
					Review.queued(tracked.getId(), checklist.getId(), "c".repeat(64), Review.TriggerSource.AUTO_REVISION, now));
			reviewItemRepository.saveAndFlush(new ReviewItem(
					autoReview, item.getId(), ReviewItem.Status.NEEDS_UPDATE, "1건 부족", "실적증명서 추가",
					List.of(new NoticeEvidence(version.getId(), null, "3쪽", "실적 2건")), List.of()
			));
			transactionTemplate.executeWithoutResult(status -> {
				Review managed = reviewRepository.findById(autoReview.getId()).orElseThrow();
				managed.markReady(now);
			});

			// Dispatch 3 notifications (+ 1 duplicate that must be ignored)
			notificationDispatchService.notifyChecklistReady(
					notice.getId(), version.getId(), checklist.getId(), version.getTitle(), 1, now.minusSeconds(120));
			notificationDispatchService.notifyChecklistReady(
					notice.getId(), version.getId(), checklist.getId(), version.getTitle(), 1, now.minusSeconds(110));
			notificationDispatchService.notifyRevisionReady(
					notice.getId(), version.getId(), 901L, "001", version.getTitle(), 2, 1, Set.of(tracked.getId()),
					now.minusSeconds(60));
			notificationDispatchService.notifyReviewReady(
					tracked.getId(), version.getId(), autoReview.getId(), Review.TriggerSource.AUTO_REVISION,
					version.getTitle(), now);

			String ownerToken = login(owner.getEmail(), "Password123!");
			String otherToken = login(other.getEmail(), "Password123!");

			// Unread count endpoint
			HttpResponse<String> countResponse = get("/notifications/unread-count", ownerToken);
			assertThat(countResponse.statusCode()).isEqualTo(200);
			assertThat(countResponse.headers().firstValue("Cache-Control")).contains("no-store");
			JsonNode countJson = json.readTree(countResponse.body());
			assertThat(countJson.path("unreadCount").asLong()).isEqualTo(3L);
			String latestId = countJson.path("latestNotificationId").asString();
			assertThat(latestId).isNotBlank();

			// Paginated list (limit=2)
			HttpResponse<String> page1Response = get("/notifications?limit=2", ownerToken);
			assertThat(page1Response.statusCode()).isEqualTo(200);
			JsonNode page1 = json.readTree(page1Response.body());
			assertThat(page1.path("unreadCount").asLong()).isEqualTo(3L);
			assertThat(page1.path("items")).hasSize(2);
			assertThat(page1.path("items").get(0).path("id").asString()).isEqualTo(latestId);
			assertThat(page1.path("items").get(0).path("type").asString()).isEqualTo("AUTO_REVIEW_ACTION_REQUIRED");
			assertThat(page1.path("items").get(0).path("targetTab").asString()).isEqualTo("CHECKLIST");
			assertThat(page1.path("items").get(0).path("read").asBoolean()).isFalse();
			assertThat(page1.path("items").get(1).path("type").asString()).isEqualTo("REVISION_READY");
			assertThat(page1.path("items").get(1).path("body").asString()).contains("기존 서류 자동 재검토 시작");
			assertThat(page1.path("items").get(1).path("targetTab").asString()).isEqualTo("CHANGES");
			String nextCursor = page1.path("nextCursor").asString();
			assertThat(nextCursor).isNotBlank();

			HttpResponse<String> page2Response = get("/notifications?limit=2&cursor=" + nextCursor, ownerToken);
			assertThat(page2Response.statusCode()).isEqualTo(200);
			JsonNode page2 = json.readTree(page2Response.body());
			assertThat(page2.path("items")).hasSize(1);
			assertThat(page2.path("items").get(0).path("type").asString()).isEqualTo("CHECKLIST_READY");
			assertThat(page2.path("nextCursor").isNull()).isTrue();

			// Other user cannot read or see owner's notifications
			HttpResponse<String> otherCount = get("/notifications/unread-count", otherToken);
			assertThat(json.readTree(otherCount.body()).path("unreadCount").asLong()).isEqualTo(0L);
			assertThat(json.readTree(otherCount.body()).path("latestNotificationId").isNull()).isTrue();

			HttpResponse<String> otherMarkRead = patch("/notifications/" + latestId + "/read", otherToken);
			assertThat(otherMarkRead.statusCode()).isEqualTo(404);
			assertThat(json.readTree(otherMarkRead.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			// Single read (idempotent)
			HttpResponse<String> firstRead = patch("/notifications/" + latestId + "/read", ownerToken);
			assertThat(firstRead.statusCode()).isEqualTo(200);
			JsonNode firstReadJson = json.readTree(firstRead.body());
			assertThat(firstReadJson.path("read").asBoolean()).isTrue();
			String firstReadAt = firstReadJson.path("readAt").asString();
			assertThat(firstReadAt).isNotBlank();

			HttpResponse<String> secondRead = patch("/notifications/" + latestId + "/read", ownerToken);
			assertThat(secondRead.statusCode()).isEqualTo(200);
			assertThat(json.readTree(secondRead.body()).path("readAt").asString()).isEqualTo(firstReadAt);

			// unreadOnly=true returns 2 items
			HttpResponse<String> unreadOnlyResp = get("/notifications?unreadOnly=true", ownerToken);
			assertThat(unreadOnlyResp.statusCode()).isEqualTo(200);
			assertThat(json.readTree(unreadOnlyResp.body()).path("items")).hasSize(2);
			assertThat(json.readTree(unreadOnlyResp.body()).path("unreadCount").asLong()).isEqualTo(2L);

			// Read all remaining
			HttpResponse<String> readAllResp = post("/notifications/read-all", ownerToken);
			assertThat(readAllResp.statusCode()).isEqualTo(200);
			assertThat(json.readTree(readAllResp.body()).path("updatedCount").asInt()).isEqualTo(2);

			HttpResponse<String> afterReadAll = get("/notifications/unread-count", ownerToken);
			assertThat(json.readTree(afterReadAll.body()).path("unreadCount").asLong()).isEqualTo(0L);

			// Validation errors
			HttpResponse<String> badLimit = get("/notifications?limit=101", ownerToken);
			assertThat(badLimit.statusCode()).isEqualTo(400);
			assertThat(json.readTree(badLimit.body()).path("code").asString()).isEqualTo("INVALID_REQUEST");

			// CORS preflight allows PATCH
			HttpRequest preflight = HttpRequest.newBuilder(
							URI.create("http://localhost:" + port + "/api/v1/notifications/" + latestId + "/read"))
					.header("Origin", "https://bidpatch.test")
					.header("Access-Control-Request-Method", "PATCH")
					.header("Access-Control-Request-Headers", "Authorization")
					.method("OPTIONS", HttpRequest.BodyPublishers.noBody())
					.build();
			HttpResponse<String> preflightResp = http.send(preflight, HttpResponse.BodyHandlers.ofString());
			assertThat(preflightResp.statusCode()).isEqualTo(200);
			assertThat(preflightResp.headers().firstValue("Access-Control-Allow-Methods").orElse(""))
					.contains("PATCH");
		} finally {
			cleanup(userIds, noticeIds);
		}
	}

	private User saveUser(String name, String email, String rawPassword) {
		return userRepository.saveAndFlush(new User(name, email, passwordEncoder.encode(rawPassword)));
	}

	private String login(String email, String password) throws Exception {
		String body = "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).isEqualTo(200);
		return json.readTree(response.body()).path("accessToken").asString();
	}

	private HttpResponse<String> get(String path, String token) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + token)
				.GET()
				.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> patch(String path, String token) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + token)
				.method("PATCH", HttpRequest.BodyPublishers.noBody())
				.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> post(String path, String token) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.header("Accept", "application/json")
				.header("Authorization", "Bearer " + token)
				.POST(HttpRequest.BodyPublishers.noBody())
				.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private void cleanup(List<Long> userIds, List<Long> noticeIds) {
		for (Long userId : userIds) {
			redisTemplate.delete("bidpatch:auth:" + userId);
			jdbc.update("delete from notifications where user_id = ?", userId);
			jdbc.update("""
					delete from review_items
					where review_id in (
						select r.id from reviews r
						join tracked_notices t on t.id = r.tracked_notice_id
						where t.user_id = ?
					)
					""", userId);
			jdbc.update("""
					delete from reviews
					where tracked_notice_id in (select id from tracked_notices where user_id = ?)
					""", userId);
			jdbc.update("delete from tracked_notices where user_id = ?", userId);
		}
		for (Long noticeId : noticeIds) {
			jdbc.update("""
					delete from checklist_items
					where checklist_id in (
						select c.id from checklists c
						join notice_versions nv on nv.id = c.notice_version_id
						where nv.notice_id = ?
					)
					""", noticeId);
			jdbc.update("""
					delete from checklists
					where notice_version_id in (select id from notice_versions where notice_id = ?)
					""", noticeId);
			jdbc.update("delete from notice_versions where notice_id = ?", noticeId);
			jdbc.update("delete from tracked_notices where notice_id = ?", noticeId);
			jdbc.update("delete from notices where id = ?", noticeId);
		}
		for (Long userId : userIds) {
			jdbc.update("delete from users where id = ?", userId);
		}
	}
}
