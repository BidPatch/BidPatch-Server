package com.bidpatch.server.notice.checklist;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.analysis.service.AnalysisAttemptWorker;
import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.checklist.repository.ChecklistItemRepository;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.domain.FailureDetails;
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
		"bidpatch.analysis.poll-delay-ms=600000"
})
class ChecklistApiTests {

	private static final String AGENT_TOKEN = "test-agent-service-token";
	private static final Instant PRIORITY_RUN_AT = Instant.parse("2000-01-01T00:00:00Z");
	private static HttpServer fakeAgent;
	private static final AtomicReference<String> submitAnalysisId = new AtomicReference<>("ana_e2e");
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
	AnalysisAttemptRepository analysisAttemptRepository;

	@Autowired
	ChecklistAnalysisService checklistAnalysisService;

	@Autowired
	AnalysisAttemptWorker analysisAttemptWorker;

	@Autowired
	TransactionTemplate transactionTemplate;

	@Test
	void runsEndToEndInitialChecklistThroughFastApiWorkerAndPublicQueryApi() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String analysisId = "ana_e2e_" + suffix;
		submitAnalysisId.set(analysisId);
		List<Long> noticeIds = new ArrayList<>();
		List<Long> userIds = new ArrayList<>();
		try {
			User owner = saveUser("체크리스트소유자", "chk-owner-" + suffix + "@example.test", "Test-Password1");
			userIds.add(owner.getId());
			String token = login(owner.getEmail(), "Test-Password1");

			Instant now = Instant.now();
			Notice notice = noticeRepository.saveAndFlush(new Notice(
					"R26BK-CHK-" + suffix, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
					now, Notice.CollectionStatus.READY, null, now));
			noticeIds.add(notice.getId());
			NoticeVersion v1 = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					notice, 1, "000", "등록공고", "공간정보시스템 유지보수 용역", "조달청", "강원특별자치도",
					now, now.plusSeconds(86400), "https://www.g2b.go.kr", "g2b/body.hwpx",
					"a".repeat(64), "b".repeat(64), now));
			NoticeAttachment att = noticeAttachmentRepository.saveAndFlush(new NoticeAttachment(
					v1, "제안요청서.hwpx", "https://www.g2b.go.kr/att", "g2b/att.hwp", "c".repeat(64)));
			TrackedNotice tracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), notice.getId(), now, null));

			// Enqueue initial checklist inside a transaction (same entry point as V1 save)
			transactionTemplate.executeWithoutResult(status -> checklistAnalysisService.enqueueInitialChecklist(v1, now));

			// 1) Initial GET returns QUEUED
			HttpResponse<String> queuedRes = get("/tracked-notices/" + tracked.getId() + "/checklist", token);
			assertThat(queuedRes.statusCode()).isEqualTo(200);
			JsonNode queuedJson = json.readTree(queuedRes.body());
			assertThat(queuedJson.path("noticeVersionId").asString()).isEqualTo(v1.getId().toString());
			assertThat(queuedJson.path("status").asString()).isEqualTo("QUEUED");
			assertThat(queuedJson.path("checklist").isNull()).isTrue();
			assertThat(queuedJson.path("failure").isNull()).isTrue();

			// 2) Prioritize this test's attempt ahead of any existing dev rows and submit POST /internal/v1/analyses
			prioritizeAttempt(v1.getId());
			analysisAttemptWorker.processNext();
			assertThat(capturedSubmitAuth.get()).isEqualTo("Bearer " + AGENT_TOKEN);
			assertThat(capturedSubmitKey.get()).isEqualTo("analysis:initial_checklist:" + v1.getId() + ":1");
			assertThat(capturedSubmitBody.get()).contains("\"type\":\"INITIAL_CHECKLIST\"")
					.contains("\"noticeVersionId\":\"" + v1.getId() + "\"");

			HttpResponse<String> runningRes = get("/tracked-notices/" + tracked.getId() + "/checklist", token);
			assertThat(runningRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(runningRes.body()).path("status").asString()).isEqualTo("RUNNING");

			// 3) Advance attempt nextRunAt so worker polls GET /internal/v1/analyses/{analysisId} -> SUCCEEDED
			pollResponseBody.set("""
					{
					  "analysisId": "%s",
					  "type": "INITIAL_CHECKLIST",
					  "status": "SUCCEEDED",
					  "result": {
					    "noticeVersionId": "%d",
					    "checklistItems": [
					      {
					        "title": "제안서 제출",
					        "applicability": "입찰 참가자 공통",
					        "requiredDocuments": ["기술제안서", "실적증명서"],
					        "criteria": "PDF 300MB 이하 전자제출",
					        "dueAt": "2026-12-24T08:00:00Z",
					        "submissionMethod": "나라장터 e발주",
					        "evidence": [
					          {
					            "noticeVersionId": "%d",
					            "attachmentId": "%d",
					            "location": "표 1 2행",
					            "excerpt": "제안서는 마감일시까지 전자제출하여야 한다."
					          }
					        ],
					        "position": 1,
					        "previousItemId": null
					      }
					    ],
					    "submissionUnits": [
					      {
					        "unitCode": "PROPOSAL",
					        "label": "제안서",
					        "applicability": null,
					        "evidence": [
					          {
					            "noticeVersionId": "%d",
					            "attachmentId": null,
					            "location": "본문 문단 3",
					            "excerpt": "제안서 제출"
					          }
					        ]
					      }
					    ]
					  },
					  "failure": null
					}
					""".formatted(analysisId, v1.getId(), v1.getId(), att.getId(), v1.getId()));

			prioritizeAttempt(v1.getId());
			analysisAttemptWorker.processNext();

			// 4) Public GET returns READY with saved items & string IDs
			HttpResponse<String> readyRes = get("/tracked-notices/" + tracked.getId() + "/checklist", token);
			assertThat(readyRes.statusCode()).isEqualTo(200);
			assertThat(readyRes.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
			JsonNode readyJson = json.readTree(readyRes.body());
			assertThat(readyJson.path("noticeVersionId").asString()).isEqualTo(v1.getId().toString());
			assertThat(readyJson.path("status").asString()).isEqualTo("READY");
			assertThat(readyJson.path("failure").isNull()).isTrue();
			assertThat(readyJson.path("checklist").path("noticeVersionId").asString()).isEqualTo(v1.getId().toString());
			JsonNode items = readyJson.path("checklist").path("items");
			assertThat(items.size()).isEqualTo(1);
			assertThat(items.get(0).path("title").asString()).isEqualTo("제안서 제출");
			assertThat(items.get(0).path("previousItemId").isNull()).isTrue();
			assertThat(items.get(0).path("requiredDocuments").get(0).asString()).isEqualTo("기술제안서");
			assertThat(items.get(0).path("evidence").get(0).path("attachmentId").asString()).isEqualTo(att.getId().toString());
		} finally {
			cleanup(noticeIds, userIds);
		}
	}

	@Test
	void enforcesAuthOwnershipVersionSelectionAndPreCollectionStates() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String analysisId = "ana_e2e_" + suffix;
		submitAnalysisId.set(analysisId);
		List<Long> noticeIds = new ArrayList<>();
		List<Long> userIds = new ArrayList<>();
		try {
			User owner = saveUser("소유자", "chk-own2-" + suffix + "@example.test", "Test-Password1");
			User other = saveUser("타인", "chk-oth2-" + suffix + "@example.test", "Test-Password1");
			userIds.addAll(List.of(owner.getId(), other.getId()));
			String ownerToken = login(owner.getEmail(), "Test-Password1");
			String otherToken = login(other.getEmail(), "Test-Password1");

			Instant now = Instant.parse("2026-12-16T09:00:00Z");

			// Unauthenticated -> 401
			assertThat(get("/tracked-notices/1/checklist", null).statusCode()).isEqualTo(401);

			// Pre-collection notice (no V1 yet, FAILED) -> 200 with noticeVersionId=null, status=FAILED
			Notice failedNotice = noticeRepository.saveAndFlush(new Notice(
					"R26BK-PRE-" + suffix, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
					now, Notice.CollectionStatus.FAILED,
					new FailureDetails("NOTICE_ORIGINAL_UNAVAILABLE", "원문 없음", false), null));
			noticeIds.add(failedNotice.getId());
			TrackedNotice preTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), failedNotice.getId(), now, null));
			HttpResponse<String> preRes = get("/tracked-notices/" + preTracked.getId() + "/checklist", ownerToken);
			assertThat(preRes.statusCode()).isEqualTo(200);
			JsonNode preJson = json.readTree(preRes.body());
			assertThat(preJson.path("noticeVersionId").isNull()).isTrue();
			assertThat(preJson.path("status").asString()).isEqualTo("FAILED");
			assertThat(preJson.path("failure").path("code").asString()).isEqualTo("NOTICE_ORIGINAL_UNAVAILABLE");

			// Two versions: V1 READY, V2 FAILED
			Notice multiNotice = noticeRepository.saveAndFlush(new Notice(
					"R26BK-MLT-" + suffix, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
					now, Notice.CollectionStatus.READY, null, now));
			noticeIds.add(multiNotice.getId());
			NoticeVersion v1 = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					multiNotice, 1, "000", "등록공고", "1차 공고", "조달청", "기관",
					now, now.plusSeconds(86400), "https://g2b.go.kr", "g2b/1.pdf", "1".repeat(64), "2".repeat(64), now));
			NoticeVersion v2 = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					multiNotice, 2, "001", "정정공고", "2차 공고", "조달청", "기관",
					now, now.plusSeconds(86400), "https://g2b.go.kr", "g2b/2.pdf", "3".repeat(64), "4".repeat(64), now));
			Checklist cl1 = checklistRepository.saveAndFlush(new Checklist(
					v1, Checklist.Status.READY, null,
					List.of(new SubmissionUnit(UnitCode.PRICE_BID, "가격입찰서", null,
							List.of(new NoticeEvidence(v1.getId(), null, "1쪽", "가격입찰서")))),
					now, now));
			checklistItemRepository.saveAndFlush(new ChecklistItem(
					cl1, null, 1, "V1 요건", null, List.of("입찰서"), null, null, null,
					List.of(new NoticeEvidence(v1.getId(), null, "1쪽", "입찰서"))));
			checklistRepository.saveAndFlush(new Checklist(
					v2, Checklist.Status.FAILED, new FailureDetails("ANALYSIS_FAILED", "파싱 실패", false),
					null, now, now));

			TrackedNotice multiTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), multiNotice.getId(), now, null));

			// Default selects latest V2 (FAILED)
			HttpResponse<String> latestRes = get("/tracked-notices/" + multiTracked.getId() + "/checklist", ownerToken);
			assertThat(latestRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(latestRes.body()).path("noticeVersionId").asString()).isEqualTo(v2.getId().toString());
			assertThat(json.readTree(latestRes.body()).path("status").asString()).isEqualTo("FAILED");
			assertThat(json.readTree(latestRes.body()).path("failure").path("detail").asString()).isEqualTo("파싱 실패");

			// Explicit ?noticeVersionId=v1 selects V1 (READY)
			HttpResponse<String> v1Res = get("/tracked-notices/" + multiTracked.getId() + "/checklist?noticeVersionId=" + v1.getId(), ownerToken);
			assertThat(v1Res.statusCode()).isEqualTo(200);
			assertThat(json.readTree(v1Res.body()).path("status").asString()).isEqualTo("READY");
			assertThat(json.readTree(v1Res.body()).path("checklist").path("items").get(0).path("title").asString()).isEqualTo("V1 요건");

			// Foreign noticeVersionId -> 404
			HttpResponse<String> foreignVersion = get("/tracked-notices/" + preTracked.getId() + "/checklist?noticeVersionId=" + v1.getId(), ownerToken);
			assertThat(foreignVersion.statusCode()).isEqualTo(404);
			assertThat(json.readTree(foreignVersion.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			// Other user -> 404
			HttpResponse<String> otherRes = get("/tracked-notices/" + multiTracked.getId() + "/checklist", otherToken);
			assertThat(otherRes.statusCode()).isEqualTo(404);
			assertThat(json.readTree(otherRes.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			// Invalid query parameter -> 400
			HttpResponse<String> invalidRes = get("/tracked-notices/" + multiTracked.getId() + "/checklist?noticeVersionId=0", ownerToken);
			assertThat(invalidRes.statusCode()).isEqualTo(400);
			assertThat(json.readTree(invalidRes.body()).path("code").asString()).isEqualTo("INVALID_REQUEST");
		} finally {
			cleanup(noticeIds, userIds);
		}
	}

	private void prioritizeAttempt(Long noticeVersionId) {
		transactionTemplate.executeWithoutResult(status -> {
			Checklist savedChecklist = checklistRepository.findByNoticeVersion_Id(noticeVersionId).orElseThrow();
			AnalysisAttempt attempt = analysisAttemptRepository
					.findFirstByChecklistIdOrderByAttemptNumberDesc(savedChecklist.getId()).orElseThrow();
			attempt.leaseUntil(PRIORITY_RUN_AT);
		});
	}

	private void cleanup(List<Long> noticeIds, List<Long> userIds) {
		for (Long userId : userIds) {
			redisTemplate.delete("bidpatch:auth:" + userId);
			jdbc.update("delete from notifications where user_id = ?", userId);
			jdbc.update("delete from tracked_notices where user_id = ?", userId);
		}
		for (Long noticeId : noticeIds) {
			jdbc.update("""
					delete from analysis_attempts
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

	private static void writeJson(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}
}
