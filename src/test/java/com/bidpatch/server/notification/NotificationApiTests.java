package com.bidpatch.server.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.bidpatch.server.mail.EmailMessage;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.outbox.EmailOutboxWorker;
import com.bidpatch.server.notice.change.domain.ChangeItem;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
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
import java.util.Map;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.mockito.ArgumentCaptor;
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
		"bidpatch.revision-monitor.enabled=false",
		"bidpatch.deadline-reminder.enabled=false",
		"bidpatch.mail.outbox.enabled=false",
		"bidpatch.web.base-url=https://app.bidpatch.test/"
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
	DocumentRepository documentRepository;

	@Autowired
	ReviewRepository reviewRepository;

	@Autowired
	ReviewItemRepository reviewItemRepository;

	@Autowired
	NotificationDispatchService notificationDispatchService;

	@Autowired
	NoticeChangeRepository noticeChangeRepository;

	@Autowired
	EmailOutboxWorker emailOutboxWorker;

	@MockitoBean
	EmailSender emailSender;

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

			Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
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
			assertThat(page1Response.body()).doesNotContain("emailStatus");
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
			assertThat(firstReadJson.has("emailStatus")).isFalse();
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

	@Test
	void sendsRevisionAndAutoReviewWithoutExposingMailOrAcceptingDecisions() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			String suffix = UUID.randomUUID().toString().substring(0, 8);
			User subscriber = userRepository.saveAndFlush(new User("구독자", "mail-on-" + suffix + "@bidpatch.test",
					passwordEncoder.encode("Password123!"), Instant.parse("2026-12-18T00:00:00Z")));
			User unverified = saveUser("미인증", "mail-unverified-" + suffix + "@bidpatch.test", "Password123!");
			User optedOut = new User("수신 거부", "mail-off-" + suffix + "@bidpatch.test", "test-hash",
					Instant.parse("2026-12-18T00:00:00Z"));
			optedOut.updateEmailNotifications(false);
			optedOut = userRepository.saveAndFlush(optedOut);
			userIds.add(subscriber.getId());
			userIds.add(unverified.getId());
			userIds.add(optedOut.getId());

			Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
			Notice notice = noticeRepository.saveAndFlush(new Notice("R26BK-MAIL-" + suffix,
					Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE, now, Notice.CollectionStatus.READY, null, now));
			noticeIds.add(notice.getId());
			NoticeVersion before = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					notice, 1, "000", "일반공고", "공공 <클라우드> 운영 용역",
					"조달청", "행정안전부", now.minusSeconds(7200), now.plusSeconds(86400),
					"https://www.g2b.go.kr/v1", "g2b/v1.pdf", "d".repeat(64), "e".repeat(64), now));
			NoticeVersion version = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					notice, 2, "001", "정정공고", "공공 <클라우드> 운영 용역",
					"조달청", "행정안전부", now.minusSeconds(3600), now.plusSeconds(86400),
					"https://www.g2b.go.kr/v2", "g2b/v2.pdf", "a".repeat(64), "b".repeat(64), now));
			NoticeChange change = noticeChangeRepository.saveAndFlush(NoticeChange.queued(before, version, now));
			transactionTemplate.executeWithoutResult(status -> noticeChangeRepository.findById(change.getId())
					.orElseThrow().markReady(List.of(new ChangeItem(ChangeItem.Category.DOCUMENT,
							ChangeItem.Kind.ADDED, "보안서약서 추가", null, List.of(), List.of()))));
			Checklist checklist = checklistRepository.saveAndFlush(Checklist.queued(version, now));
			ChecklistItem item = checklistItemRepository.saveAndFlush(new ChecklistItem(
					checklist, null, 1, "보안서약서", "필수", List.of("보안서약서"), "서명 필요", null, "나라장터",
					List.of(new NoticeEvidence(version.getId(), null, "3쪽", "보안서약서"))));
			transactionTemplate.executeWithoutResult(status ->
					checklistRepository.findById(checklist.getId()).orElseThrow().markReady(List.of(), now));

			TrackedNotice subscribed = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(subscriber.getId(), notice.getId(), now, null));
			trackedNoticeRepository.saveAndFlush(new TrackedNotice(unverified.getId(), notice.getId(), now, null));
			trackedNoticeRepository.saveAndFlush(new TrackedNotice(optedOut.getId(), notice.getId(), now, null));

			Document document = documentRepository.saveAndFlush(new Document(subscribed.getId(), null,
					"제안서.pdf", "application/pdf", 128L, suffix + ".pdf", suffix, "a".repeat(64), now, null));
			Review autoReview = reviewRepository.saveAndFlush(Review.queued(
					subscribed.getId(), checklist.getId(), ReviewAnalysisService.documentSetHash(List.of(document)),
					Review.TriggerSource.AUTO_REVISION, now));
			reviewItemRepository.saveAndFlush(new ReviewItem(autoReview, item.getId(), ReviewItem.Status.MISSING,
					"서약서 없음", "보안서약서를 올려 주세요", List.of(), List.of()));
			transactionTemplate.executeWithoutResult(status ->
					reviewRepository.findById(autoReview.getId()).orElseThrow().markReady(now));

			for (int round = 0; round < 2; round++) {
				notificationDispatchService.notifyRevisionReady(notice.getId(), version.getId(), change.getId(), "001",
						version.getTitle(), 1, 1, Set.of(subscribed.getId()), now);
				notificationDispatchService.notifyReviewReady(subscribed.getId(), version.getId(), autoReview.getId(),
						Review.TriggerSource.AUTO_REVISION, version.getTitle(), now);
			}

			List<String> queued = jdbc.queryForList(
					"select template_code from email_outbox where user_id in (?, ?, ?) order by id",
					String.class, subscriber.getId(), unverified.getId(), optedOut.getId());
			assertThat(queued).containsExactly("REVISION_READY", "AUTO_REVIEW_ACTION_REQUIRED_V2");
			assertThat(jdbc.queryForObject("select count(*) from notifications where user_id in (?, ?)",
					Integer.class, unverified.getId(), optedOut.getId())).isEqualTo(2);

			String ownerToken = login(subscriber.getEmail(), "Password123!");
			String otherToken = login(unverified.getEmail(), "Password123!");
			HttpResponse<String> list = get("/notifications", ownerToken);
			assertThat(list.statusCode()).isEqualTo(200);
			assertThat(list.body()).doesNotContain("emailStatus", "textBody", "htmlBody", "allowedActions");
			JsonNode page = json.readTree(list.body()).path("items");
			assertThat(page).hasSize(2);
			JsonNode review = page.get(0);
			assertThat(review.path("type").asString()).isEqualTo("AUTO_REVIEW_ACTION_REQUIRED");
			assertThat(review.path("reviewId").asString()).isEqualTo(autoReview.getId().toString());
			assertThat(review.path("targetTab").asString()).isEqualTo("CHECKLIST");
			assertThat(json.readTree(get("/notifications", otherToken).body()).path("items")).hasSize(1);

			// 이전 탭에서 보낸 유효한 요청도 메일 내용을 조회하거나 대기열을 변경할 수 없다.
			String path = "/notifications/" + review.path("id").asString();
			String url = path + "/email";
			String query = "select * from email_outbox where user_id = ? order by id";
			List<Map<String, Object>> beforeRequests = jdbc.queryForList(query, subscriber.getId());
			assertThat(beforeRequests).hasSize(2).allSatisfy(row -> {
				assertThat(row.get("status")).isEqualTo("PENDING");
				assertThat(row.get("attempt_count")).isEqualTo(0);
				assertThat(row.get("approved_at")).isNull();
			});
			for (String token : List.of(ownerToken, otherToken)) {
				HttpResponse<String> response = get(url, token);
				assertThat(response.statusCode()).isEqualTo(404);
				assertThat(response.body()).doesNotContain("textBody", "보안서약서", subscriber.getEmail());
				for (String action : List.of("APPROVE", "REJECT", "CANCEL")) {
					String payload = "{\"action\":\"" + action + "\",\"revision\":0}";
					assertThat(patchJson(url, token, payload).statusCode()).isIn(404, 405);
				}
			}
			HttpResponse<String> read = patch(path + "/read", ownerToken);
			assertThat(read.statusCode()).isEqualTo(200);
			assertThat(read.body()).doesNotContain("emailStatus");
			JsonNode result = json.readTree(read.body());
			assertThat(result.path("read").asBoolean()).isTrue();
			assertThat(result.path("id")).isEqualTo(review.path("id"));
			assertThat(result.path("targetTab").asString()).isEqualTo("CHECKLIST");
			assertThat(jdbc.queryForList(query, subscriber.getId())).isEqualTo(beforeRequests);
			verify(emailSender, never()).send(any());

			emailOutboxWorker.processBatch();
			assertThat(emailOutboxWorker.processBatch()).isZero();
			ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
			verify(emailSender, times(2)).send(sent.capture());
			assertThat(sent.getAllValues()).extracting(EmailMessage::to).containsOnly(subscriber.getEmail());
			EmailMessage revisionMail = sent.getAllValues().stream()
					.filter(message -> message.subject().startsWith("[BidPatch] 정정공고")).findFirst().orElseThrow();
			assertThat(revisionMail.subject()).isEqualTo("[BidPatch] 정정공고(001) 반영 · 공공 <클라우드> 운영 용역");
			String guidance = "등록한 서류를 다시 검토하고 있어요. 보완할 항목이 있으면 메일로 알려드릴게요.";
			assertThat(revisionMail.textBody()).contains("R26BK-MAIL-" + suffix, "[첨부 변경] 보안서약서 추가", guidance,
					"https://app.bidpatch.test/#/detail?id=" + subscribed.getId() + "&tab=changes")
					.doesNotContain("초안", "승인");
			assertThat(revisionMail.htmlBody()).contains("공공 &lt;클라우드&gt; 운영 용역", guidance)
					.doesNotContain("<클라우드>", "초안", "승인");
			EmailMessage actionMail = sent.getAllValues().stream()
					.filter(message -> message.subject().startsWith("[BidPatch] 정정 후 서류 보완 필요 1건"))
					.findFirst().orElseThrow();
			assertThat(actionMail.textBody()).contains("[미확인] 보안서약서", "다음 조치: 보안서약서를 올려 주세요",
					"https://app.bidpatch.test/#/detail?id=" + subscribed.getId() + "&tab=checklist");
			assertThat(actionMail.htmlBody()).contains("공공 &lt;클라우드&gt; 운영 용역",
					"https://app.bidpatch.test/#/detail?id=" + subscribed.getId() + "&amp;tab=checklist")
					.doesNotContain("<클라우드>", "승인", "거절", "/email");
			assertThat(jdbc.queryForList(query, subscriber.getId())).hasSize(2).allSatisfy(row -> {
				assertThat(row.get("status")).isEqualTo("SENT");
				assertThat(row.get("attempt_count")).isEqualTo(1);
				assertThat(row.get("approved_at")).isNull();
			});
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

	private HttpResponse<String> patchJson(String path, String token, String payload) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + token)
				.method("PATCH", HttpRequest.BodyPublishers.ofString(payload))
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
			jdbc.update("delete from email_outbox where user_id = ?", userId);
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
			jdbc.update("delete from documents where tracked_notice_id in "
					+ "(select id from tracked_notices where user_id = ?)", userId);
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
			jdbc.update("""
					delete from notice_changes
					where to_version_id in (select id from notice_versions where notice_id = ?)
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
