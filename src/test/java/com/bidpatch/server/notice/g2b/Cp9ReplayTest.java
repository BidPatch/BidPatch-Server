package com.bidpatch.server.notice.g2b;

import com.bidpatch.server.analysis.service.AnalysisAttemptWorker;
import com.bidpatch.server.cp9.Cp9Containers;
import com.bidpatch.server.cp9.Cp9Report;
import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.mail.outbox.EmailOutboxWorker;
import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService;
import com.bidpatch.server.submission.document.service.DocumentService;
import com.bidpatch.server.submission.review.service.ReviewAnalysisService;
import com.bidpatch.server.tracking.imports.dto.NoticeImportCandidateRequest;
import com.bidpatch.server.tracking.imports.service.NoticeImportService;
import com.bidpatch.server.tracking.imports.service.NoticeImportWorker;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Tag("cp9")
@Import(Cp9Procurement.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"server.address=127.0.0.1", "bidpatch.revision-monitor.enabled=true",
		"bidpatch.web.base-url=http://localhost:5173"
})
class Cp9ReplayTest extends Cp9Containers {
	private static final String TOKEN = UUID.randomUUID().toString();
	private static final boolean LIVE = Boolean.getBoolean("cp9.live");
	private static final String RUN = System.getProperty("cp9.run", UUID.randomUUID().toString());
	private static final Path PRIVATE = Path.of("build", "cp9-private", RUN).toAbsolutePath();
	private static final int PORT = localPort();

	private static int localPort() {
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			return socket.getLocalPort();
		} catch (Exception exception) {
			throw new IllegalStateException(exception);
		}
	}

	@DynamicPropertySource
	static void agent(DynamicPropertyRegistry properties) {
		properties.add("BIDPATCH_AGENT_BASE_URL", () -> "http://127.0.0.1:" + PORT);
		properties.add("BIDPATCH_AGENT_SERVICE_TOKEN", () -> TOKEN);
	}

	@LocalServerPort int webPort;
	@Autowired Environment environment;
	@Autowired Cp9Procurement procurement;
	@Autowired NoticeImportService imports;
	@Autowired NoticeImportWorker importer;
	@Autowired NoticeRevisionMonitorService monitor;
	@Autowired AnalysisAttemptWorker analysis;
	@Autowired DocumentService documents;
	@Autowired ReviewAnalysisService reviews;
	@Autowired UserRepository users;
	@Autowired PasswordEncoder passwords;
	@Autowired JdbcTemplate db;
	@Autowired EmailOutboxWorker mailWorker;
	@Autowired ObjectMapper json;
	@MockitoBean EmailSender sender;
	private Cp9AgentStub stub;
	private final List<Map<String, String>> cases = new ArrayList<>();
	private String phase = "SETUP";
	private final HttpClient client = HttpClient.newHttpClient();
	private String session;

	@Test
	void revisionFollowedByAutomaticReview() throws Exception {
		try (Cp9LiveAgent live = new Cp9LiveAgent()) {
			check("false".equals(environment.getProperty("bidpatch.scheduling.enabled")));
			check("false".equals(environment.getProperty("bidpatch.mail.enabled")));
			check(number("select count(*) from analysis_attempts") == 0);
			if (LIVE) live.start(PORT, TOKEN, db.getDataSource(), PRIVATE);
			else stub = new Cp9AgentStub(PORT, TOKEN, db);
			flow();
		} catch (Exception | AssertionError error) {
			try {
				Cp9Report.record("F01", "INTERRUPTED", "QA", "-", "-", phase,
						error.getClass().getSimpleName(), Map.of("completed", true), Map.of());
			} catch (AssertionError recorded) {
				error.addSuppressed(recorded);
			}
			throw error;
		} finally {
			if (stub != null) stub.close();
		}
	}

	private void flow() throws Exception {
		phase = "IMPORT";
		Long u1 = register("first");
		Long u2 = register("second");
		long notice = number("select id from notices where notice_number=?", Cp9Procurement.NUMBER);
		long track = number("select id from tracked_notices where user_id=? and notice_id=?", u1, notice);
		check(number("select count(*) from tracked_notices where user_id=? and notice_id=? and id<>?", u2, notice, track) == 1);
		drain(1);
		record("V1", "000", "INITIAL_CHECKLIST", Map.of("ready", 1, "users", 2), Map.of(
				"ready", number("select count(*) from checklists c join notice_versions v on c.notice_version_id=v.id "
						+ "where c.status='READY' and v.official_revision='000' and v.version_number=1"),
				"users", number("select count(*) from tracked_notices where notice_id=?", notice)), "C01");

		phase = "MANUAL";
		Long original = upload(u1, track, "C", null);
		check(number("select count(*) from reviews") == 0);
		reviews.enqueueReviewForLatest(u1, track);
		drain(2);
		record("MANUAL", "000", "DOCUMENT_REVIEW", Map.of("review", 1, "satisfied", true), Map.of(
				"review", number("select count(*) from reviews where trigger_source='MANUAL' and status='READY'"),
				"satisfied", satisfied(original)), "C02");

		phase = "AUTO";
		procurement.advance();
		String outcome = monitor.checkNotice(notice).name();
		check(outcome.equals("NEW_VERSION_SAVED"));
		drain(4);
		String base = "/tracked-notices/" + track;
		session = login();
		JsonNode change = get(base + "/changes").path("items").path(0);
		JsonNode checklist = get(base + "/checklist");
		String v2 = change.path("toVersionId").asString();
		check("READY".equals(change.path("comparisonStatus").asString()));
		check("READY".equals(checklist.path("status").asString()) && v2.equals(checklist.path("noticeVersionId").asString()));
		JsonNode previous = get(base + "/review-results").path("result");
		check(v2.equals(previous.path("noticeVersionId").asString()));
		String item = reviewedItem(previous, original, "NEEDS_UPDATE");
		boolean paired = false;
		for (JsonNode delta : change.path("changes")) {
			if (delta.path("kind").asString().equals("UPDATED")
					&& !delta.path("beforeEvidence").isEmpty()
					&& !delta.path("beforeEvidence").toString().contains("무상")
					&& delta.path("afterEvidence").toString().contains("무상")) {
				for (JsonNode linked : delta.path("checklistItemIds").path("after")) {
					if (item.equals(linked.asString())) paired = true;
				}
			}
		}
		Map<String, Object> observed = new LinkedHashMap<>();
		observed.put("revision", number("select count(*) from notice_changes where comparison_status='READY'"));
		observed.put("linked", number("select count(*) from checklist_items where previous_item_id is not null") > 0);
		observed.put("v2", number("select count(*) from checklists c join notice_versions v on c.notice_version_id=v.id "
				+ "where c.status='READY' and v.official_revision='001' and v.version_number=2"));
		observed.put("autoU1", number("select count(*) from reviews r join review_documents d on d.review_id=r.id "
				+ "join checklists c on c.id=r.checklist_id join notice_versions v on v.id=c.notice_version_id "
				+ "where r.trigger_source='AUTO_REVISION' and r.status='READY' and v.official_revision='001' "
				+ "and r.tracked_notice_id=? and d.document_id=?", track, original));
		observed.put("reviewsU2", number("select count(*) from reviews where tracked_notice_id<>?", track));
		observed.put("findings", number("select count(*) from review_items i join reviews r on i.review_id=r.id "
				+ "where r.trigger_source='AUTO_REVISION' and i.status='NEEDS_UPDATE' and length(i.next_action)>0 "
				+ "and json_length(i.notice_evidence)>0 and json_length(i.document_evidence)>0") > 0);
		observed.put("citations", paired);
		observed.put("m1", number("select count(*) from notifications where type='REVISION_READY'"));
		observed.put("m2", number("select count(*) from email_outbox where template_code='AUTO_REVIEW_ACTION_REQUIRED' "
				+ "and status='WAITING_APPROVAL' and user_id=?", u1));
		observed.put("autoNotifications", number("select count(*) from notifications where "
				+ "type='AUTO_REVIEW_ACTION_REQUIRED' and user_id=?", u1));
		record("AUTO", "001", outcome, Map.of("revision", 1, "linked", true, "v2", 1, "autoU1", 1,
				"reviewsU2", 0, "findings", true, "citations", true, "m1", 2, "m2", 1, "autoNotifications", 1),
				observed, "C03", "C04");
		recheck(notice, "S02", "REPEAT", "NO_CHANGE", 0);
		db.update("update notices set last_content_verified_at=date_sub(utc_timestamp(), interval 8 day) where id=?", notice);
		recheck(notice, "S03", "DOWNLOAD", "CONTENT_VERIFIED_UNCHANGED", 1);
		procurement.outage = true;
		recheck(notice, "F01", "OUTAGE", "LOOKUP_FAILED", 0);
		procurement.outage = false;
		inspect();

		phase = "REPLACEMENT";
		Long replacement = upload(u1, track, "D", original);
		session = login();
		JsonNode pending = get(base + "/review-results");
		check("NOT_REQUESTED".equals(pending.path("status").asString()));
		check(previous.path("id").equals(pending.path("history").path(0).path("reviewId")));
		check(number("select count(*) from analysis_attempts") == 4);
		reviews.enqueueReviewForLatest(u1, track);
		drain(5);
		session = login();
		JsonNode current = get(base + "/review-results").path("result");
		boolean sameItem = item.equals(reviewedItem(current, replacement, "SATISFIED"));
		JsonNode historical = get(base + "/review-results?reviewId=" + previous.path("id").asString()).path("result");
		check(previous.path("items").equals(historical.path("items")));
		check(!current.path("id").equals(previous.path("id")) && v2.equals(current.path("noticeVersionId").asString()));
		record("REPLACEMENT", "001", "DOCUMENT_REVIEW", Map.of("satisfied", true, "attempts", 5),
				Map.of("satisfied", sameItem && satisfied(replacement), "attempts", number("select count(*) from analysis_attempts")), "C05");
		inspect();
	}

	private String reviewedItem(JsonNode result, Long document, String expected) {
		check(document.toString().equals(result.path("documentIds").path(0).asString()));
		for (JsonNode item : result.path("items")) {
			if (!expected.equals(item.path("status").asString()) || !item.path("noticeEvidence").toString().contains("무상")) continue;
			for (JsonNode evidence : item.path("documentEvidence")) {
				if (document.toString().equals(evidence.path("documentId").asString())
						&& evidence.path("excerpt").asString().contains("무상") == expected.equals("SATISFIED")) {
					return item.path("checklistItemId").asString();
				}
			}
		}
		throw new AssertionError("검토 항목과 문서 인용 불일치");
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + webPort + "/api/v1" + path))
				.timeout(Duration.ofSeconds(15));
	}

	private String login() throws Exception {
		String payload = json.writeValueAsString(Map.of("email", "first@cp9.example", "password", "Cp9-Replay-Only!"));
		HttpRequest request = request("/auth/login").header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(payload)).build();
		return response(request).path("accessToken").asString();
	}

	private JsonNode get(String path) throws Exception {
		return response(request(path).header("Authorization", "Bearer " + session).GET().build());
	}

	private JsonNode response(HttpRequest request) throws Exception {
		HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
		check(response.statusCode() == 200);
		return json.readTree(response.body());
	}

	private boolean satisfied(Long document) {
		return number("select count(*) from review_items i join reviews r on r.id=i.review_id "
				+ "join review_documents d on d.review_id=r.id where r.status='READY' and d.document_id=? "
				+ "and r.trigger_source='MANUAL' and i.status='SATISFIED' and json_length(i.document_evidence)>0 "
				+ "and json_length(i.notice_evidence)>0", document) > 0;
	}

	private void inspect() throws Exception {
		int seconds = Integer.getInteger("cp9.inspect", 0);
		if (seconds > 0) {
			System.out.println("CP9 " + phase + " · http://127.0.0.1:" + webPort + " · " + seconds + "초");
			Instant until = Instant.now().plusSeconds(seconds);
			while (Instant.now().isBefore(until)) {
				mailWorker.processBatch();
				Thread.sleep(1000L);
			}
		}
	}

	private Long register(String alias) {
		User user = users.saveAndFlush(new User("가상 담당자", alias + "@cp9.example",
				passwords.encode("Cp9-Replay-Only!"), Instant.now()));
		imports.createNoticeImport(user.getId(), "cp9-" + alias,
				List.of(new NoticeImportCandidateRequest(Cp9Procurement.NUMBER, null)));
		importer.processNext();
		return user.getId();
	}

	private Long upload(Long user, long track, String label, Long replaces) {
		MockMultipartFile file = new MockMultipartFile("file", label + ".pdf", "application/pdf", Cp9Procurement.pdf(label));
		return Long.valueOf(documents.uploadDocument(user, track, "qa-" + label, replaces, file).document().id());
	}

	private void drain(int target) throws Exception {
		Instant deadline = Instant.now().plusSeconds(LIVE ? (target - cases.size()) * 905L : 60);
		while (true) {
			if (stub != null) stub.verify();
			check(number("select count(*) from analysis_attempts where status='FAILED' or attempt_number<>1") == 0);
			check(number("select count(*) from analysis_attempts") <= target);
			List<String> ids = db.queryForList("select analysis_id from analysis_attempts where status='SUCCEEDED' order by id",
					String.class);
			while (cases.size() < ids.size()) {
				String analysisId = ids.get(cases.size());
				long attempt = number("select id from analysis_attempts where analysis_id=? and status='SUCCEEDED'", analysisId);
				cases.add(Map.of("caseId", "C%02d".formatted(cases.size() + 1), "analysisId", analysisId,
						"springAttemptId", Long.toString(attempt), "executionMode", LIVE ? "real" : "stub"));
				if (LIVE) Files.writeString(PRIVATE.resolve("cases.json"),
						json.writeValueAsString(Map.of("runId", RUN, "cases", cases)));
			}
			if (ids.size() == target) return;
			check(Instant.now().isBefore(deadline));
			check(number("select count(*) from analysis_attempts where status in ('QUEUED','POLLING')") == 1);
			if (!LIVE) db.update("update analysis_attempts set next_run_at=utc_timestamp() where status='POLLING'");
			analysis.processNext();
			Thread.sleep(LIVE ? 1000 : 80);
		}
	}

	private void recheck(long id, String scenario, String variant, String expected, int downloads) {
		phase = scenario;
		Map<String, Object> actual = new LinkedHashMap<>();
		Map<String, Object> wanted = new LinkedHashMap<>();
		Map<String, String> tables = Map.of("versions", "notice_versions", "attempts", "analysis_attempts",
				"changes", "notice_changes", "reviews", "reviews", "notifications", "notifications", "mailRows", "email_outbox");
		Map<String, Long> before = new LinkedHashMap<>();
		tables.forEach((key, table) -> before.put(key, number("select count(*) from " + table)));
		int files = procurement.downloads.get();
		String reason = monitor.checkNotice(id).name();
		tables.forEach((key, table) -> {
			actual.put(key, number("select count(*) from " + table) - before.get(key));
			wanted.put(key, 0);
		});
		actual.put("downloads", procurement.downloads.get() - files);
		actual.put("reason", reason);
		actual.put("senderCalls", Mockito.mockingDetails(sender).getInvocations().stream()
				.filter(invocation -> invocation.getMethod().getName().equals("send")).count());
		wanted.put("senderCalls", 0);
		wanted.put("reason", expected);
		wanted.put("downloads", downloads);
		Cp9Report.record(scenario, variant, "U1+U2", "V2", "001", variant, reason, wanted, actual);
	}

	private void record(String variant, String revision, String reason, Map<String, ?> expected,
			Map<String, ?> observed, String... labels) {
		Cp9Report.record("S01", variant, "U1", revision.equals("000") ? "V1" : "V2", revision, phase, reason,
				expected, observed, LIVE ? List.of(labels) : List.of());
		check(expected.entrySet().stream().allMatch(entry ->
				json.writeValueAsString(entry.getValue()).equals(json.writeValueAsString(observed.get(entry.getKey())))));
	}

	private long number(String sql, Object... params) {
		return db.queryForObject(sql, Long.class, params);
	}

	private void check(boolean ok) {
		if (!ok) throw new AssertionError("CP9 " + phase);
	}
}
