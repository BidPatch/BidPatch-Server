package com.bidpatch.server.submission.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.analysis.domain.AnalysisAttempt;
import com.bidpatch.server.analysis.repository.AnalysisAttemptRepository;
import com.bidpatch.server.analysis.service.AnalysisAttemptWorker;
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
import com.bidpatch.server.submission.review.domain.ReviewDocument;
import com.bidpatch.server.submission.review.repository.ReviewDocumentRepository;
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
class ReviewApiTests {

	private static final String AGENT_TOKEN = "test-agent-review-token";
	private static final Instant PRIORITY_RUN_AT = Instant.parse("2000-01-01T00:00:00Z");
	private static HttpServer fakeAgent;
	private static final AtomicReference<String> submitAnalysisId = new AtomicReference<>("ana_rev_e2e");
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
	DocumentRepository documentRepository;

	@Autowired
	ReviewRepository reviewRepository;

	@Autowired
	ReviewDocumentRepository reviewDocumentRepository;

	@Autowired
	AnalysisAttemptRepository analysisAttemptRepository;

	@Autowired
	AnalysisAttemptWorker analysisAttemptWorker;

	@Autowired
	TransactionTemplate transactionTemplate;

	@Test
	void runsEndToEndDocumentReviewLifecycleFromNotRequestedThroughReadyAndHistory() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String analysisId = "ana_rev_e2e_" + suffix;
		submitAnalysisId.set(analysisId);
		List<Long> noticeIds = new ArrayList<>();
		List<Long> userIds = new ArrayList<>();
		try {
			User owner = saveUser("검토소유자", "rev-owner-" + suffix + "@example.test", "Test-Password1");
			userIds.add(owner.getId());
			String token = login(owner.getEmail(), "Test-Password1");

			Instant now = Instant.now();
			Notice notice = noticeRepository.saveAndFlush(new Notice(
					"R26BK-REV-" + suffix, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
					now, Notice.CollectionStatus.READY, null, now));
			noticeIds.add(notice.getId());
			NoticeVersion v1 = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					notice, 1, "000", "등록공고", "네트워크 유지관리 용역", "조달청", "대구시",
					now, now.plusSeconds(86400), "https://www.g2b.go.kr", "g2b/body.pdf",
					"a".repeat(64), "b".repeat(64), now));
			NoticeAttachment att = noticeAttachmentRepository.saveAndFlush(new NoticeAttachment(
					v1, "제안요청서.pdf", "https://www.g2b.go.kr/att", "g2b/att.pdf", "c".repeat(64)));
			TrackedNotice tracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), notice.getId(), now, null));
			Checklist checklist = checklistRepository.saveAndFlush(
					new Checklist(v1, Checklist.Status.READY, null, List.of(), now, now));
			ChecklistItem item1 = checklistItemRepository.saveAndFlush(new ChecklistItem(
					checklist, null, 1, "사업자등록증 제출", "입찰자 공통", List.of("사업자등록증"),
					null, null, null, List.of(new NoticeEvidence(v1.getId(), att.getId(), "1쪽", "사업자등록증을 제출한다."))));
			ChecklistItem item2 = checklistItemRepository.saveAndFlush(new ChecklistItem(
					checklist, null, 2, "유사 실적증명서 2건", "입찰자 공통", List.of("실적증명서"),
					"2건 이상", null, null, List.of(new NoticeEvidence(v1.getId(), att.getId(), "3쪽", "유사 사업 실적증명서 2건을 제출한다."))));

			// 1) No uploads -> GET NO_UPLOADS, POST 409 NO_UPLOADED_DOCUMENTS
			HttpResponse<String> noUploadsRes = get("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(noUploadsRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(noUploadsRes.body()).path("status").asString()).isEqualTo("NO_UPLOADS");

			HttpResponse<String> noDocsPost = post("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(noDocsPost.statusCode()).isEqualTo(409);
			assertThat(json.readTree(noDocsPost.body()).path("code").asString()).isEqualTo("NO_UPLOADED_DOCUMENTS");

			// 2) Upload 1 document -> GET (default & explicit latest noticeVersionId) returns NOT_REQUESTED
			Document doc1 = documentRepository.saveAndFlush(new Document(
					tracked.getId(), null, "증빙1.pdf", "application/pdf", 1024L,
					"user-documents/" + tracked.getId() + "/doc1.pdf", "key1-" + suffix, "d".repeat(64), now, null));

			HttpResponse<String> notReqRes = get(
					"/tracked-notices/" + tracked.getId() + "/review-results?noticeVersionId=" + v1.getId(), token);
			assertThat(notReqRes.statusCode()).isEqualTo(200);
			JsonNode notReqJson = json.readTree(notReqRes.body());
			assertThat(notReqJson.path("status").asString()).isEqualTo("NOT_REQUESTED");
			assertThat(notReqJson.path("result").isNull()).isTrue();
			assertThat(notReqJson.path("history").isEmpty()).isTrue();

			// 3) POST starts review -> 202 Accepted + Location + no-store
			HttpResponse<String> startRes = post("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(startRes.statusCode()).isEqualTo(202);
			assertThat(startRes.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
			JsonNode startJson = json.readTree(startRes.body());
			String reviewId = startJson.path("reviewId").asString();
			assertThat(startRes.headers().firstValue("Location").orElse(""))
					.isEqualTo("/api/v1/tracked-notices/" + tracked.getId() + "/review-results?reviewId=" + reviewId);
			assertThat(startJson.path("noticeVersionId").asString()).isEqualTo(v1.getId().toString());
			assertThat(startJson.path("checklistId").asString()).isEqualTo(checklist.getId().toString());
			assertThat(startJson.path("status").asString()).isEqualTo("QUEUED");

			// Duplicate POST while QUEUED returns same reviewId with 202
			HttpResponse<String> dupStartRes = post("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(dupStartRes.statusCode()).isEqualTo(202);
			assertThat(json.readTree(dupStartRes.body()).path("reviewId").asString()).isEqualTo(reviewId);

			// 4) Worker submits to FastAPI -> RUNNING
			prioritizeReviewAttempt(Long.parseLong(reviewId));
			analysisAttemptWorker.processNext();
			assertThat(capturedSubmitAuth.get()).isEqualTo("Bearer " + AGENT_TOKEN);
			assertThat(capturedSubmitKey.get()).isEqualTo("analysis:document_review:" + reviewId + ":1");
			assertThat(capturedSubmitBody.get()).contains("\"type\":\"DOCUMENT_REVIEW\"")
					.contains("\"reviewId\":\"" + reviewId + "\"");

			HttpResponse<String> runningRes = get("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(runningRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(runningRes.body()).path("status").asString()).isEqualTo("RUNNING");

			// 5) Worker polls SUCCEEDED -> READY
			pollResponseBody.set("""
					{
					  "analysisId": "%s",
					  "type": "DOCUMENT_REVIEW",
					  "status": "SUCCEEDED",
					  "result": {
					    "reviewId": "%s",
					    "items": [
					      {
					        "checklistItemId": "%d",
					        "status": "NEEDS_UPDATE",
					        "reason": "유사 사업 실적 1건만 확인되었다.",
					        "nextAction": "유사 사업 실적증명서 1건을 추가 업로드하세요.",
					        "noticeEvidence": [
					          {"noticeVersionId": "%d", "attachmentId": "%d", "location": "3쪽", "excerpt": "유사 사업 실적증명서 2건을 제출한다."}
					        ],
					        "documentEvidence": [
					          {"documentId": "%d", "location": "2쪽", "excerpt": "유사 사업 실적 1건"}
					        ]
					      },
					      {
					        "checklistItemId": "%d",
					        "status": "SATISFIED",
					        "reason": "사업자등록증이 확인되었다.",
					        "nextAction": null,
					        "noticeEvidence": [
					          {"noticeVersionId": "%d", "attachmentId": "%d", "location": "1쪽", "excerpt": "사업자등록증을 제출한다."}
					        ],
					        "documentEvidence": [
					          {"documentId": "%d", "location": "1쪽", "excerpt": "사업자등록증 사본"}
					        ]
					      }
					    ]
					  },
					  "failure": null
					}
					""".formatted(
					analysisId, reviewId,
					item2.getId(), v1.getId(), att.getId(), doc1.getId(),
					item1.getId(), v1.getId(), att.getId(), doc1.getId()));

			prioritizeReviewAttempt(Long.parseLong(reviewId));
			analysisAttemptWorker.processNext();

			HttpResponse<String> readyRes = get("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(readyRes.statusCode()).isEqualTo(200);
			assertThat(readyRes.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
			JsonNode readyJson = json.readTree(readyRes.body());
			assertThat(readyJson.path("status").asString()).isEqualTo("READY");
			assertThat(readyJson.path("result").path("id").asString()).isEqualTo(reviewId);
			assertThat(readyJson.path("result").path("documentIds").get(0).asString()).isEqualTo(doc1.getId().toString());
			JsonNode items = readyJson.path("result").path("items");
			assertThat(items.size()).isEqualTo(2);
			// Returned in checklist position order (item1 then item2)
			assertThat(items.get(0).path("checklistItemId").asString()).isEqualTo(item1.getId().toString());
			assertThat(items.get(0).path("status").asString()).isEqualTo("SATISFIED");
			assertThat(items.get(0).path("nextAction").isNull()).isTrue();
			assertThat(items.get(1).path("checklistItemId").asString()).isEqualTo(item2.getId().toString());
			assertThat(items.get(1).path("status").asString()).isEqualTo("NEEDS_UPDATE");
			assertThat(readyJson.path("history").size()).isEqualTo(1);

			// 6) Repeat POST on already READY doc set -> 200 OK without new attempt
			HttpResponse<String> alreadyReadyPost = post("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(alreadyReadyPost.statusCode()).isEqualTo(200);
			assertThat(json.readTree(alreadyReadyPost.body()).path("reviewId").asString()).isEqualTo(reviewId);
			assertThat(json.readTree(alreadyReadyPost.body()).path("status").asString()).isEqualTo("READY");

			// 7) Adding a second document makes latest view NOT_REQUESTED while keeping review #1 in history & by reviewId
			documentRepository.saveAndFlush(new Document(
					tracked.getId(), null, "추가실적.pdf", "application/pdf", 2048L,
					"user-documents/" + tracked.getId() + "/doc2.pdf", "key2-" + suffix, "e".repeat(64), now, null));

			HttpResponse<String> afterAddRes = get("/tracked-notices/" + tracked.getId() + "/review-results", token);
			assertThat(afterAddRes.statusCode()).isEqualTo(200);
			JsonNode afterAddJson = json.readTree(afterAddRes.body());
			assertThat(afterAddJson.path("status").asString()).isEqualTo("NOT_REQUESTED");
			assertThat(afterAddJson.path("result").isNull()).isTrue();
			assertThat(afterAddJson.path("history").size()).isEqualTo(1);
			assertThat(afterAddJson.path("history").get(0).path("reviewId").asString()).isEqualTo(reviewId);

			HttpResponse<String> pinnedRes = get(
					"/tracked-notices/" + tracked.getId() + "/review-results?reviewId=" + reviewId, token);
			assertThat(pinnedRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(pinnedRes.body()).path("status").asString()).isEqualTo("READY");
			assertThat(json.readTree(pinnedRes.body()).path("result").path("documentIds").size()).isEqualTo(1);
		} finally {
			cleanup(noticeIds, userIds);
		}
	}

	@Test
	void enforcesAuthConflictsHistoricalVersionsPaginationAndFailedRerun() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		List<Long> noticeIds = new ArrayList<>();
		List<Long> userIds = new ArrayList<>();
		try {
			User owner = saveUser("검토소유자2", "rev-own2-" + suffix + "@example.test", "Test-Password1");
			User other = saveUser("타인2", "rev-oth2-" + suffix + "@example.test", "Test-Password1");
			userIds.addAll(List.of(owner.getId(), other.getId()));
			String ownerToken = login(owner.getEmail(), "Test-Password1");
			String otherToken = login(other.getEmail(), "Test-Password1");

			// Unauthenticated -> 401
			assertThat(get("/tracked-notices/1/review-results", null).statusCode()).isEqualTo(401);
			assertThat(post("/tracked-notices/1/review-results", null).statusCode()).isEqualTo(401);

			Instant now = Instant.parse("2026-12-17T06:00:00Z");
			Notice notice = noticeRepository.saveAndFlush(new Notice(
					"R26BK-REV2-" + suffix, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
					now, Notice.CollectionStatus.READY, null, now));
			noticeIds.add(notice.getId());
			NoticeVersion v1 = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					notice, 1, "000", "등록공고", "1차", "조달청", "기관",
					now, now.plusSeconds(86400), "https://g2b.go.kr", "g2b/1.pdf", "1".repeat(64), "2".repeat(64), now));
			NoticeVersion v2 = noticeVersionRepository.saveAndFlush(new NoticeVersion(
					notice, 2, "001", "정정공고", "2차", "조달청", "기관",
					now, now.plusSeconds(86400), "https://g2b.go.kr", "g2b/2.pdf", "3".repeat(64), "4".repeat(64), now));
			TrackedNotice tracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), notice.getId(), now, null));

			Checklist cl1 = checklistRepository.saveAndFlush(new Checklist(v1, Checklist.Status.READY, null, List.of(), now, now));
			checklistItemRepository.saveAndFlush(new ChecklistItem(
					cl1, null, 1, "V1 요건", null, List.of("입찰서"), null, null, null,
					List.of(new NoticeEvidence(v1.getId(), null, "1쪽", "입찰서"))));
			Checklist cl2 = checklistRepository.saveAndFlush(new Checklist(v2, Checklist.Status.RUNNING, null, List.of(), now, now));

			Document doc = documentRepository.saveAndFlush(new Document(
					tracked.getId(), null, "서류.pdf", "application/pdf", 512L,
					"user-documents/" + tracked.getId() + "/f.pdf", "kf-" + suffix, "f".repeat(64), now, null));

			// V2 checklist RUNNING -> GET WAITING_FOR_CHECKLIST, POST 409 CHECKLIST_NOT_READY
			HttpResponse<String> waitingRes = get("/tracked-notices/" + tracked.getId() + "/review-results", ownerToken);
			assertThat(waitingRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(waitingRes.body()).path("status").asString()).isEqualTo("WAITING_FOR_CHECKLIST");

			HttpResponse<String> notReadyPost = post("/tracked-notices/" + tracked.getId() + "/review-results", ownerToken);
			assertThat(notReadyPost.statusCode()).isEqualTo(409);
			assertThat(json.readTree(notReadyPost.body()).path("code").asString()).isEqualTo("CHECKLIST_NOT_READY");

			// Saved reviews on historical V1 (2 reviews for pagination test)
			Review v1Rev1 = reviewRepository.saveAndFlush(new Review(
					tracked.getId(), cl1.getId(), "1".repeat(64), Review.Status.FAILED,
					new FailureDetails("ANALYSIS_FAILED", "실패1", false), now, now, null));
			Review v1Rev2 = reviewRepository.saveAndFlush(new Review(
					tracked.getId(), cl1.getId(), "2".repeat(64), Review.Status.FAILED,
					new FailureDetails("ANALYSIS_FAILED", "실패2", false), now.plusSeconds(10), now.plusSeconds(10), null));
			reviewDocumentRepository.saveAndFlush(new ReviewDocument(v1Rev1, doc.getId()));
			reviewDocumentRepository.saveAndFlush(new ReviewDocument(v1Rev2, doc.getId()));

			// Historical version query with limit=1 pagination
			HttpResponse<String> histPage1 = get(
					"/tracked-notices/" + tracked.getId() + "/review-results?noticeVersionId=" + v1.getId() + "&limit=1",
					ownerToken);
			assertThat(histPage1.statusCode()).isEqualTo(200);
			JsonNode page1Json = json.readTree(histPage1.body());
			assertThat(page1Json.path("status").asString()).isEqualTo("FAILED");
			assertThat(page1Json.path("history").size()).isEqualTo(1);
			assertThat(page1Json.path("history").get(0).path("reviewId").asString()).isEqualTo(v1Rev2.getId().toString());
			String nextCursor = page1Json.path("nextCursor").asString();
			assertThat(nextCursor).isEqualTo(v1Rev2.getId().toString());

			HttpResponse<String> histPage2 = get(
					"/tracked-notices/" + tracked.getId() + "/review-results?noticeVersionId=" + v1.getId()
							+ "&limit=1&cursor=" + nextCursor,
					ownerToken);
			assertThat(histPage2.statusCode()).isEqualTo(200);
			JsonNode page2Json = json.readTree(histPage2.body());
			assertThat(page2Json.path("history").size()).isEqualTo(1);
			assertThat(page2Json.path("history").get(0).path("reviewId").asString()).isEqualTo(v1Rev1.getId().toString());
			assertThat(page2Json.path("nextCursor").isNull()).isTrue();

			// Mismatched noticeVersionId + reviewId -> 404
			HttpResponse<String> mismatchRes = get(
					"/tracked-notices/" + tracked.getId() + "/review-results?noticeVersionId=" + v2.getId()
							+ "&reviewId=" + v1Rev1.getId(),
					ownerToken);
			assertThat(mismatchRes.statusCode()).isEqualTo(404);
			assertThat(json.readTree(mismatchRes.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			// Other user -> 404 on GET & POST
			assertThat(get("/tracked-notices/" + tracked.getId() + "/review-results", otherToken).statusCode()).isEqualTo(404);
			assertThat(post("/tracked-notices/" + tracked.getId() + "/review-results", otherToken).statusCode()).isEqualTo(404);

			// Invalid query params -> 400
			assertThat(get("/tracked-notices/" + tracked.getId() + "/review-results?limit=0", ownerToken).statusCode()).isEqualTo(400);
			assertThat(get("/tracked-notices/" + tracked.getId() + "/review-results?cursor=0", ownerToken).statusCode()).isEqualTo(400);

			// Mark V2 checklist READY with an item and a FAILED review -> POST requeues with attempt #2
			transactionTemplate.executeWithoutResult(status -> {
				Checklist managedCl2 = checklistRepository.findById(cl2.getId()).orElseThrow();
				managedCl2.markReady(List.of(), now);
				checklistItemRepository.saveAndFlush(new ChecklistItem(
						managedCl2, null, 1, "V2 요건", null, List.of("입찰서"), null, null, null,
						List.of(new NoticeEvidence(v2.getId(), null, "1쪽", "입찰서"))));
				String hash = com.bidpatch.server.submission.review.service.ReviewAnalysisService.documentSetHash(List.of(doc));
				Review failedV2 = reviewRepository.saveAndFlush(new Review(
						tracked.getId(), managedCl2.getId(), hash, Review.Status.FAILED,
						new FailureDetails("ANALYSIS_FAILED", "이전 실패", false), now, now, null));
				reviewDocumentRepository.saveAndFlush(new ReviewDocument(failedV2, doc.getId()));
				AnalysisAttempt failedAttempt = AnalysisAttempt.queuedForReview(
						failedV2.getId(), 1, now, now, now.plusSeconds(900));
				failedAttempt.markFailed(new FailureDetails("ANALYSIS_FAILED", "이전 실패", false));
				analysisAttemptRepository.saveAndFlush(failedAttempt);
			});

			HttpResponse<String> rerunRes = post("/tracked-notices/" + tracked.getId() + "/review-results", ownerToken);
			assertThat(rerunRes.statusCode()).isEqualTo(202);
			JsonNode rerunJson = json.readTree(rerunRes.body());
			assertThat(rerunJson.path("status").asString()).isEqualTo("QUEUED");
			Long rerunReviewId = Long.parseLong(rerunJson.path("reviewId").asString());
			AnalysisAttempt latestAttempt = analysisAttemptRepository
					.findFirstByReviewIdOrderByAttemptNumberDesc(rerunReviewId).orElseThrow();
			assertThat(latestAttempt.getAttemptNumber()).isEqualTo(2);
			assertThat(latestAttempt.getStatus()).isEqualTo(AnalysisAttempt.Status.QUEUED);
		} finally {
			cleanup(noticeIds, userIds);
		}
	}

	private void prioritizeReviewAttempt(Long reviewId) {
		transactionTemplate.executeWithoutResult(status -> {
			AnalysisAttempt attempt = analysisAttemptRepository
					.findFirstByReviewIdOrderByAttemptNumberDesc(reviewId).orElseThrow();
			attempt.leaseUntil(PRIORITY_RUN_AT);
		});
	}

	private void cleanup(List<Long> noticeIds, List<Long> userIds) {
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

	private HttpResponse<String> post(String path, String token) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.POST(HttpRequest.BodyPublishers.noBody());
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
