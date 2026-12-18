package com.bidpatch.server.notice.change;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.analysis.service.AnalysisAttemptWorker;
import com.bidpatch.server.notice.change.domain.ChangeItem;
import com.bidpatch.server.notice.change.domain.ChecklistItemIds;
import com.bidpatch.server.notice.change.domain.NoticeChange;
import com.bidpatch.server.notice.change.repository.NoticeChangeRepository;
import com.bidpatch.server.notice.change.service.RevisionAnalysisService;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.submission.review.domain.Review;
import com.bidpatch.server.submission.review.repository.ReviewRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
class NoticeChangeApiTests {

	private static final String AGENT_TOKEN = "test-agent-revision-token";
	private static final Instant PRIORITY_RUN_AT = Instant.parse("2000-01-01T00:00:00Z");
	private static HttpServer fakeAgent;
	private static final AtomicReference<String> submitAnalysisId = new AtomicReference<>("ana_chg_e2e");
	private static final AtomicReference<String> pollResponseBody = new AtomicReference<>("");
	private static final AtomicReference<String> capturedSubmitAuth = new AtomicReference<>("");
	private static final AtomicReference<String> capturedSubmitKey = new AtomicReference<>("");
	private static final AtomicReference<String> capturedSubmitBody = new AtomicReference<>("");

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@BeforeAll
	static void startFakeAgent() throws IOException {
		fakeAgent = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		fakeAgent.createContext("/internal/v1/analyses", exchange -> {
			String method = exchange.getRequestMethod();
			if ("POST".equals(method)) {
				capturedSubmitAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
				capturedSubmitKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
				capturedSubmitBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
				writeJson(exchange, 202, "{\"analysisId\":\"" + submitAnalysisId.get() + "\",\"status\":\"QUEUED\"}");
				return;
			}
			if ("GET".equals(method)) {
				writeJson(exchange, 200, pollResponseBody.get());
				return;
			}
			writeJson(exchange, 405, "{}");
		});
		fakeAgent.start();
	}

	@AfterAll
	static void stopFakeAgent() {
		if (fakeAgent != null) {
			fakeAgent.stop(0);
		}
	}

	@DynamicPropertySource
	static void dynamicProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
		registry.add("BIDPATCH_AGENT_BASE_URL", () -> "http://127.0.0.1:" + fakeAgent.getAddress().getPort());
		registry.add("BIDPATCH_AGENT_SERVICE_TOKEN", () -> AGENT_TOKEN);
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
	TransactionTemplate transactionTemplate;

	@Autowired
	UserRepository userRepository;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	NoticeRepository noticeRepository;

	@Autowired
	NoticeVersionRepository noticeVersionRepository;

	@Autowired
	NoticeAttachmentRepository noticeAttachmentRepository;

	@Autowired
	TrackedNoticeRepository trackedNoticeRepository;

	@Autowired
	ChecklistRepository checklistRepository;

	@Autowired
	ChecklistItemRepository checklistItemRepository;

	@Autowired
	DocumentRepository documentRepository;

	@Autowired
	ReviewRepository reviewRepository;

	@Autowired
	NoticeChangeRepository noticeChangeRepository;

	@Autowired
	AnalysisAttemptRepository analysisAttemptRepository;

	@Autowired
	RevisionAnalysisService revisionAnalysisService;

	@Autowired
	AnalysisAttemptWorker analysisAttemptWorker;

	@Test
	void revisionEndToEndAppliesChangesUpdatesChecklistAndAutoQueuesReviewForUsersWithDocuments() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			Instant now = Instant.now();
			String emailWithDoc = "chg-doc-" + UUID.randomUUID() + "@example.com";
			String emailNoDoc = "chg-nodoc-" + UUID.randomUUID() + "@example.com";
			User userWithDoc = saveUser("서류보유자", emailWithDoc, "password-1234");
			User userNoDoc = saveUser("서류미보유자", emailNoDoc, "password-1234");
			userIds.add(userWithDoc.getId());
			userIds.add(userNoDoc.getId());
			String tokenWithDoc = login(emailWithDoc, "password-1234");
			String tokenNoDoc = login(emailNoDoc, "password-1234");

			Notice notice = saveNotice("R26BK-CHG-" + UUID.randomUUID().toString().substring(0, 8), Notice.Status.ACTIVE, now);
			noticeIds.add(notice.getId());
			TrackedNotice trackedWithDoc = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(userWithDoc.getId(), notice.getId(), now, null));
			TrackedNotice trackedNoDoc = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(userNoDoc.getId(), notice.getId(), now, null));

			NoticeVersion v1 = saveVersion(notice, 1, "000", now.plus(Duration.ofDays(3)), now);
			NoticeAttachment v1Att = noticeAttachmentRepository.saveAndFlush(
					new NoticeAttachment(v1, "제안요청서_v1.pdf", "https://www.g2b.go.kr/v1.pdf", "g2b/v1.pdf", "1".repeat(64)));
			Checklist v1Checklist = Checklist.queued(v1, now);
			v1Checklist.markReady(List.of(), now);
			v1Checklist = checklistRepository.saveAndFlush(v1Checklist);
			ChecklistItem v1Item = checklistItemRepository.saveAndFlush(new ChecklistItem(
					v1Checklist,
					null,
					1,
					"유사 사업 실적 제출",
					"입찰 참가자 공통",
					List.of("실적증명서"),
					"유사 사업 실적 1건",
					null,
					"나라장터 전자제출",
					List.of(new NoticeEvidence(v1.getId(), v1Att.getId(), "3쪽 제출 서류", "유사 사업 실적증명서 1건"))
			));

			// User A has 1 active PDF document
			documentRepository.saveAndFlush(new Document(
					trackedWithDoc.getId(),
					null,
					"실적증명서.pdf",
					"application/pdf",
					1024L,
					"user-documents/" + trackedWithDoc.getId() + "/proof.pdf",
					"idem-doc-" + UUID.randomUUID(),
					"f".repeat(64),
					now,
					null
			));

			// V2 arrives -> enqueueRevision in transaction
			NoticeVersion v2 = saveVersion(notice, 2, "001", now.plus(Duration.ofDays(5)), now.plusSeconds(60));
			NoticeAttachment v2Att = noticeAttachmentRepository.saveAndFlush(
					new NoticeAttachment(v2, "정정_제안요청서_v2.pdf", "https://www.g2b.go.kr/v2.pdf", "g2b/v2.pdf", "2".repeat(64)));
			transactionTemplate.executeWithoutResult(status ->
					revisionAnalysisService.enqueueRevision(v1, v2, now.plusSeconds(60)));

			NoticeChange change = noticeChangeRepository.findByToVersion_Id(v2.getId()).orElseThrow();
			AnalysisAttempt attempt = analysisAttemptRepository
					.findFirstByNoticeChangeIdOrderByAttemptNumberDesc(change.getId())
					.orElseThrow();
			jdbc.update("update analysis_attempts set next_run_at = ? where id = ?",
					java.sql.Timestamp.from(PRIORITY_RUN_AT), attempt.getId());

			// 1. QUEUED state visible via 2.18 GET /changes
			HttpResponse<String> queuedRes = get("/tracked-notices/" + trackedWithDoc.getId() + "/changes", tokenWithDoc);
			assertThat(queuedRes.statusCode()).isEqualTo(200);
			assertThat(queuedRes.headers().firstValue("Cache-Control")).contains("no-store");
			JsonNode queuedBody = json.readTree(queuedRes.body());
			assertThat(queuedBody.path("items")).hasSize(1);
			assertThat(queuedBody.path("items").get(0).path("comparisonStatus").asString()).isEqualTo("QUEUED");
			assertThat(queuedBody.path("items").get(0).path("changes").isNull()).isTrue();
			assertThat(queuedBody.path("items").get(0).path("failure").isNull()).isTrue();

			// 2. Worker SUBMIT -> FastAPI 202
			String analysisId = "ana_chg_" + UUID.randomUUID().toString().substring(0, 8);
			submitAnalysisId.set(analysisId);
			analysisAttemptWorker.processNext();

			assertThat(capturedSubmitAuth.get()).isEqualTo("Bearer " + AGENT_TOKEN);
			assertThat(capturedSubmitKey.get()).isEqualTo("analysis:revision:" + v2.getId() + ":1");
			assertThat(capturedSubmitBody.get())
					.contains("\"type\":\"REVISION\"")
					.contains("\"fromVersionId\":\"" + v1.getId() + "\"")
					.contains("\"toVersionId\":\"" + v2.getId() + "\"");

			HttpResponse<String> runningChanges = get(
					"/tracked-notices/" + trackedWithDoc.getId() + "/changes?toVersionId=" + v2.getId(), tokenWithDoc);
			assertThat(json.readTree(runningChanges.body()).path("items").get(0).path("comparisonStatus").asString())
					.isEqualTo("RUNNING");
			HttpResponse<String> runningChecklist = get(
					"/tracked-notices/" + trackedWithDoc.getId() + "/checklist?noticeVersionId=" + v2.getId(), tokenWithDoc);
			assertThat(json.readTree(runningChecklist.body()).path("status").asString()).isEqualTo("RUNNING");

			// 3. Worker POLL SUCCEEDED -> validates, persists V2 checklist + NoticeChange READY + auto-enqueues review for User A
			jdbc.update("update analysis_attempts set next_run_at = ? where id = ?",
					java.sql.Timestamp.from(PRIORITY_RUN_AT), attempt.getId());
			pollResponseBody.set("""
					{
					  "analysisId": "%s",
					  "type": "REVISION",
					  "status": "SUCCEEDED",
					  "result": {
					    "fromVersionId": "%d",
					    "toVersionId": "%d",
					    "changes": [
					      {
					        "category": "REQUIREMENT",
					        "kind": "UPDATED",
					        "summary": "유사 사업 실적 요구 건수가 1건에서 2건으로 변경됐다.",
					        "beforeEvidence": [
					          {"noticeVersionId": "%d", "attachmentId": "%d", "location": "3쪽 제출 서류", "excerpt": "유사 사업 실적증명서 1건"}
					        ],
					        "afterEvidence": [
					          {"noticeVersionId": "%d", "attachmentId": "%d", "location": "3쪽 제출 서류", "excerpt": "유사 사업 실적증명서 2건"}
					        ],
					        "previousItemIds": ["%d"],
					        "newItemPositions": [1]
					      }
					    ],
					    "checklistItems": [
					      {
					        "title": "유사 사업 실적 제출",
					        "applicability": "입찰 참가자 공통",
					        "requiredDocuments": ["실적증명서"],
					        "criteria": "유사 사업 실적 2건",
					        "dueAt": "2026-12-23T09:00:00Z",
					        "submissionMethod": "나라장터 전자제출",
					        "evidence": [
					          {"noticeVersionId": "%d", "attachmentId": "%d", "location": "3쪽 제출 서류", "excerpt": "유사 사업 실적증명서 2건"}
					        ],
					        "position": 1,
					        "previousItemId": "%d"
					      }
					    ],
					    "submissionUnits": [
					      {
					        "unitCode": "PRICE_BID",
					        "label": "가격입찰서",
					        "applicability": null,
					        "evidence": [
					          {"noticeVersionId": "%d", "attachmentId": null, "location": "공고문", "excerpt": "가격입찰서 전자제출"}
					        ]
					      }
					    ]
					  },
					  "failure": null
					}
					""".formatted(
					analysisId,
					v1.getId(), v2.getId(),
					v1.getId(), v1Att.getId(),
					v2.getId(), v2Att.getId(),
					v1Item.getId(),
					v2.getId(), v2Att.getId(),
					v1Item.getId(),
					v2.getId()
			));
			analysisAttemptWorker.processNext();

			// 4. Verify 2.10 V2 checklist READY & linked to v1Item
			HttpResponse<String> v2ChecklistRes = get(
					"/tracked-notices/" + trackedWithDoc.getId() + "/checklist?noticeVersionId=" + v2.getId(), tokenWithDoc);
			assertThat(v2ChecklistRes.statusCode()).isEqualTo(200);
			JsonNode v2ChecklistBody = json.readTree(v2ChecklistRes.body());
			assertThat(v2ChecklistBody.path("status").asString()).isEqualTo("READY");
			String v2ItemId = v2ChecklistBody.path("checklist").path("items").get(0).path("id").asString();
			assertThat(v2ChecklistBody.path("checklist").path("items").get(0).path("previousItemId").asString())
					.isEqualTo(v1Item.getId().toString());

			// 5. Verify 2.18 GET /changes READY with mapped checklistItemIds.after == [v2ItemId]
			HttpResponse<String> readyChangesRes = get(
					"/tracked-notices/" + trackedWithDoc.getId() + "/changes", tokenWithDoc);
			assertThat(readyChangesRes.statusCode()).isEqualTo(200);
			JsonNode readyChangesBody = json.readTree(readyChangesRes.body());
			JsonNode changeNode = readyChangesBody.path("items").get(0);
			assertThat(changeNode.path("changeId").asString()).isEqualTo(change.getId().toString());
			assertThat(changeNode.path("fromVersionId").asString()).isEqualTo(v1.getId().toString());
			assertThat(changeNode.path("toVersionId").asString()).isEqualTo(v2.getId().toString());
			assertThat(changeNode.path("comparisonStatus").asString()).isEqualTo("READY");
			assertThat(changeNode.path("failure").isNull()).isTrue();
			JsonNode itemChange = changeNode.path("changes").get(0);
			assertThat(itemChange.path("category").asString()).isEqualTo("REQUIREMENT");
			assertThat(itemChange.path("kind").asString()).isEqualTo("UPDATED");
			assertThat(itemChange.path("checklistItemIds").path("before").get(0).asString())
					.isEqualTo(v1Item.getId().toString());
			assertThat(itemChange.path("checklistItemIds").path("after").get(0).asString())
					.isEqualTo(v2ItemId);
			assertThat(itemChange.path("beforeEvidence").get(0).path("attachmentId").asString())
					.isEqualTo(v1Att.getId().toString());
			assertThat(itemChange.path("afterEvidence").get(0).path("attachmentId").asString())
					.isEqualTo(v2Att.getId().toString());

			// 6. Verify auto re-review: User A (with doc) -> QUEUED, User B (no docs) -> NO_UPLOADS
			HttpResponse<String> reviewWithDocRes = get(
					"/tracked-notices/" + trackedWithDoc.getId() + "/review-results?noticeVersionId=" + v2.getId(),
					tokenWithDoc);
			assertThat(reviewWithDocRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(reviewWithDocRes.body()).path("status").asString()).isEqualTo("QUEUED");
			Checklist v2ChecklistEntity = checklistRepository.findByNoticeVersion_Id(v2.getId()).orElseThrow();
			List<Review> userAReviews = reviewRepository.findByTrackedNoticeIdAndChecklistIdOrderByIdDesc(
					trackedWithDoc.getId(), v2ChecklistEntity.getId(), org.springframework.data.domain.PageRequest.of(0, 10));
			assertThat(userAReviews).hasSize(1);

			HttpResponse<String> reviewNoDocRes = get(
					"/tracked-notices/" + trackedNoDoc.getId() + "/review-results?noticeVersionId=" + v2.getId(),
					tokenNoDoc);
			assertThat(reviewNoDocRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(reviewNoDocRes.body()).path("status").asString()).isEqualTo("NO_UPLOADS");
		} finally {
			cleanup(userIds, noticeIds);
		}
	}

	@Test
	void supportsPaginationToVersionFilterFailedStatusAndMonitorQueries() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			Instant now = Instant.now();
			String email = "chg-page-" + UUID.randomUUID() + "@example.com";
			User user = saveUser("페이징테스터", email, "password-1234");
			userIds.add(user.getId());
			String token = login(email, "password-1234");

			// Urgent active notice (deadline in 6h)
			Notice urgentNotice = saveNotice("R26BK-URG-" + UUID.randomUUID().toString().substring(0, 8), Notice.Status.ACTIVE, now);
			noticeIds.add(urgentNotice.getId());
			TrackedNotice tracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(user.getId(), urgentNotice.getId(), now, null));

			NoticeVersion v1 = saveVersion(urgentNotice, 1, "000", now.plus(Duration.ofDays(3)), now.minusSeconds(180));
			NoticeVersion v2 = saveVersion(urgentNotice, 2, "001", now.plus(Duration.ofDays(2)), now.minusSeconds(120));
			NoticeVersion v3 = saveVersion(urgentNotice, 3, "002", now.plus(Duration.ofHours(6)), now.minusSeconds(60));

			NoticeChange c1 = NoticeChange.queued(v1, v2, now.minusSeconds(120));
			c1.markReady(List.of(new ChangeItem(
					ChangeItem.Category.DEADLINE,
					ChangeItem.Kind.UPDATED,
					"마감일 변경",
					new ChecklistItemIds(List.of(), List.of()),
					List.of(new NoticeEvidence(v1.getId(), null, "공고문", "기존 마감")),
					List.of(new NoticeEvidence(v2.getId(), null, "공고문", "변경 마감"))
			)));
			c1 = noticeChangeRepository.saveAndFlush(c1);

			NoticeChange c2 = NoticeChange.queued(v2, v3, now.minusSeconds(60));
			c2.markFailed(new FailureDetails("ANALYSIS_FAILED", "비교 실패", false));
			c2 = noticeChangeRepository.saveAndFlush(c2);

			// Non-urgent active notice (deadline in 5 days) & ENDED notice
			Notice regularNotice = saveNotice("R26BK-REG-" + UUID.randomUUID().toString().substring(0, 8), Notice.Status.ACTIVE, now);
			Notice endedNotice = saveNotice("R26BK-END-" + UUID.randomUUID().toString().substring(0, 8), Notice.Status.ENDED, now);
			noticeIds.add(regularNotice.getId());
			noticeIds.add(endedNotice.getId());
			trackedNoticeRepository.saveAndFlush(new TrackedNotice(user.getId(), regularNotice.getId(), now, null));
			trackedNoticeRepository.saveAndFlush(new TrackedNotice(user.getId(), endedNotice.getId(), now, null));
			saveVersion(regularNotice, 1, "000", now.plus(Duration.ofDays(5)), now);
			saveVersion(endedNotice, 1, "000", now.plus(Duration.ofHours(2)), now);

			// Cursor pagination: page 1 -> c2 (FAILED), page 2 -> c1 (READY)
			HttpResponse<String> page1 = get("/tracked-notices/" + tracked.getId() + "/changes?limit=1", token);
			assertThat(page1.statusCode()).isEqualTo(200);
			JsonNode p1Body = json.readTree(page1.body());
			assertThat(p1Body.path("items")).hasSize(1);
			assertThat(p1Body.path("items").get(0).path("changeId").asString()).isEqualTo(c2.getId().toString());
			assertThat(p1Body.path("items").get(0).path("comparisonStatus").asString()).isEqualTo("FAILED");
			assertThat(p1Body.path("items").get(0).path("changes").isNull()).isTrue();
			assertThat(p1Body.path("items").get(0).path("failure").path("code").asString()).isEqualTo("ANALYSIS_FAILED");
			String cursor = p1Body.path("nextCursor").asString();
			assertThat(cursor).isEqualTo(c2.getId().toString());

			HttpResponse<String> page2 = get(
					"/tracked-notices/" + tracked.getId() + "/changes?limit=1&cursor=" + cursor, token);
			assertThat(page2.statusCode()).isEqualTo(200);
			JsonNode p2Body = json.readTree(page2.body());
			assertThat(p2Body.path("items")).hasSize(1);
			assertThat(p2Body.path("items").get(0).path("changeId").asString()).isEqualTo(c1.getId().toString());
			assertThat(p2Body.path("nextCursor").isNull()).isTrue();

			// V1 toVersionId returns 200 OK with empty items
			HttpResponse<String> v1Filter = get(
					"/tracked-notices/" + tracked.getId() + "/changes?toVersionId=" + v1.getId(), token);
			assertThat(v1Filter.statusCode()).isEqualTo(200);
			assertThat(json.readTree(v1Filter.body()).path("items")).isEmpty();

			// Verify monitorable & urgent queries in real MySQL
			List<Notice.Status> activeStatuses = List.of(Notice.Status.ACTIVE, Notice.Status.UNKNOWN);
			List<Long> dailyIds = noticeRepository.findMonitorableIds(activeStatuses);
			assertThat(dailyIds).contains(urgentNotice.getId(), regularNotice.getId());
			assertThat(dailyIds).doesNotContain(endedNotice.getId());

			List<Long> urgentIds = noticeRepository.findUrgentMonitorableIds(
					activeStatuses, now, now.plus(Duration.ofHours(24)));
			assertThat(urgentIds).contains(urgentNotice.getId());
			assertThat(urgentIds).doesNotContain(regularNotice.getId(), endedNotice.getId());
		} finally {
			cleanup(userIds, noticeIds);
		}
	}

	@Test
	void enforcesAuthOwnershipForeignVersionAndValidationErrors() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			Instant now = Instant.parse("2026-12-18T03:30:00Z");
			String ownerEmail = "chg-own-" + UUID.randomUUID() + "@example.com";
			String otherEmail = "chg-oth-" + UUID.randomUUID() + "@example.com";
			User owner = saveUser("소유자", ownerEmail, "password-1234");
			User other = saveUser("타인", otherEmail, "password-1234");
			userIds.add(owner.getId());
			userIds.add(other.getId());
			String ownerToken = login(ownerEmail, "password-1234");
			String otherToken = login(otherEmail, "password-1234");

			Notice noticeA = saveNotice("R26BK-CA-" + UUID.randomUUID().toString().substring(0, 8), Notice.Status.ACTIVE, now);
			Notice noticeB = saveNotice("R26BK-CB-" + UUID.randomUUID().toString().substring(0, 8), Notice.Status.ACTIVE, now);
			noticeIds.add(noticeA.getId());
			noticeIds.add(noticeB.getId());

			TrackedNotice activeTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), noticeA.getId(), now, null));
			TrackedNotice untracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), noticeB.getId(), now, now.plusSeconds(10)));
			NoticeVersion versionB = saveVersion(noticeB, 1, "000", now.plus(Duration.ofDays(2)), now);

			assertThat(get("/tracked-notices/" + activeTracked.getId() + "/changes", null).statusCode()).isEqualTo(401);
			assertThat(get("/tracked-notices/" + activeTracked.getId() + "/changes", otherToken).statusCode()).isEqualTo(404);
			assertThat(get("/tracked-notices/" + untracked.getId() + "/changes", ownerToken).statusCode()).isEqualTo(404);
			assertThat(get("/tracked-notices/" + activeTracked.getId() + "/changes?toVersionId=" + versionB.getId(),
					ownerToken).statusCode()).isEqualTo(404);

			assertThat(get("/tracked-notices/" + activeTracked.getId() + "/changes?limit=0", ownerToken).statusCode())
					.isEqualTo(400);
			assertThat(get("/tracked-notices/" + activeTracked.getId() + "/changes?limit=101", ownerToken).statusCode())
					.isEqualTo(400);
			assertThat(get("/tracked-notices/" + activeTracked.getId() + "/changes?toVersionId=0", ownerToken).statusCode())
					.isEqualTo(400);
			assertThat(get("/tracked-notices/" + activeTracked.getId() + "/changes?cursor=0", ownerToken).statusCode())
					.isEqualTo(400);
		} finally {
			cleanup(userIds, noticeIds);
		}
	}

	private Notice saveNotice(String noticeNumber, Notice.Status status, Instant now) {
		return noticeRepository.saveAndFlush(new Notice(
				noticeNumber,
				Notice.ProcurementRoute.SERVICE,
				status,
				now,
				Notice.CollectionStatus.READY,
				null,
				now
		));
	}

	private NoticeVersion saveVersion(
			Notice notice,
			int versionNumber,
			String officialRevision,
			Instant bidDeadlineAt,
			Instant now
	) {
		return noticeVersionRepository.saveAndFlush(new NoticeVersion(
				notice,
				versionNumber,
				officialRevision,
				versionNumber == 1 ? "등록공고" : "정정공고",
				"테스트 공고 V" + versionNumber,
				"조달청",
				"수요기관",
				now,
				bidDeadlineAt,
				"https://www.g2b.go.kr/notice/" + versionNumber,
				"g2b/ref-" + notice.getId() + "-v" + versionNumber + ".pdf",
				"m".repeat(64),
				"s".repeat(64),
				now
		));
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
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.GET();
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private void cleanup(List<Long> userIds, List<Long> noticeIds) {
		for (Long userId : userIds) {
			redisTemplate.delete("bidpatch:auth:" + userId);
			jdbc.update("""
					delete from analysis_attempts
					where review_id in (
						select r.id from reviews r
						join tracked_notices t on t.id = r.tracked_notice_id
						where t.user_id = ?
					)
					""", userId);
			jdbc.update("""
					delete from review_items
					where review_id in (
						select r.id from reviews r
						join tracked_notices t on t.id = r.tracked_notice_id
						where t.user_id = ?
					)
					""", userId);
			jdbc.update("""
					delete from review_documents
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
			jdbc.update("""
					delete from documents
					where tracked_notice_id in (select id from tracked_notices where user_id = ?)
					""", userId);
			jdbc.update("delete from tracked_notices where user_id = ?", userId);
		}
		for (Long noticeId : noticeIds) {
			jdbc.update("""
					delete from analysis_attempts
					where notice_change_id in (
						select nc.id from notice_changes nc
						join notice_versions nv on nv.id = nc.to_version_id
						where nv.notice_id = ?
					)
					""", noticeId);
			jdbc.update("""
					delete from analysis_attempts
					where checklist_id in (
						select c.id from checklists c
						join notice_versions nv on nv.id = c.notice_version_id
						where nv.notice_id = ?
					)
					""", noticeId);
			jdbc.update("""
					delete from notice_changes
					where to_version_id in (select id from notice_versions where notice_id = ?)
					""", noticeId);
			jdbc.update("""
					update checklist_items set previous_item_id = null
					where checklist_id in (
						select c.id from checklists c
						join notice_versions nv on nv.id = c.notice_version_id
						where nv.notice_id = ?
					)
					""", noticeId);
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
					delete from notice_attachments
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

	private static void writeJson(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}
}
