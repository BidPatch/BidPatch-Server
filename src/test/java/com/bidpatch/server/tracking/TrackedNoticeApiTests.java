package com.bidpatch.server.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.mail.EmailSender;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.EmailVerificationTestSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"BIDPATCH_WEB_ORIGIN=https://bidpatch.test",
		"BIDPATCH_G2B_SERVICE_KEY="
})
class TrackedNoticeApiTests {

	@TempDir
	static Path storageRoot;

	@Container
	static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@DynamicPropertySource
	static void dynamicProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.host", redis::getHost);
		registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
		registry.add("spring.data.redis.password", () -> "");
		registry.add("spring.data.redis.ssl.enabled", () -> false);
		registry.add("BIDPATCH_STORAGE_ROOT", () -> storageRoot.toAbsolutePath().toString());
	}

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	int port;

	@Autowired
	ObjectMapper json;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoBean
	EmailSender emailSender;

	@Autowired
	StringRedisTemplate redisTemplate;

	@Autowired
	NoticeRepository noticeRepository;

	@Autowired
	NoticeVersionRepository noticeVersionRepository;

	@Autowired
	NoticeAttachmentRepository noticeAttachmentRepository;

	@Autowired
	TrackedNoticeRepository trackedNoticeRepository;

	@Autowired
	NoticeImportRepository noticeImportRepository;

	@Test
	void queriesTrackedNoticesVersionsAttachmentsAndEnforcesGlobalUserAuth() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String ownerEmail = "owner-" + suffix + "@example.test";
		String otherEmail = "other-" + suffix + "@example.test";
		String password = "Test-Password1";
		String ownerRedisKey = null;
		String otherRedisKey = null;
		List<Long> noticeIds = new ArrayList<>();
		Long ownerId = null;
		Long otherId = null;
		try {
			ownerId = signup(ownerEmail, password);
			otherId = signup(otherEmail, password);
			ownerRedisKey = "bidpatch:auth:" + ownerId;
			otherRedisKey = "bidpatch:auth:" + otherId;
			String ownerToken = login(ownerEmail, password);
			String otherToken = login(otherEmail, password);

			// Confirm UserSummary.userId() helper is never serialized into JSON responses.
			HttpResponse<String> meResponse = send("/users/me", "GET", null, ownerToken, null);
			assertThat(meResponse.statusCode()).isEqualTo(200);
			JsonNode meUser = json.readTree(meResponse.body()).path("user");
			assertThat(meUser.has("userId")).isFalse();
			assertThat(meUser.path("id").stringValue()).isEqualTo(ownerId.toString());

			Instant now = Instant.parse("2026-12-15T06:00:00Z");
			Notice activeNotice = noticeRepository.save(new Notice("R26BK-ACT-" + suffix,
					Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE, now,
					Notice.CollectionStatus.READY, null, now));
			Notice endedNotice = noticeRepository.save(new Notice("R26BK-END-" + suffix,
					Notice.ProcurementRoute.SERVICE, Notice.Status.ENDED, now,
					Notice.CollectionStatus.READY, null, now));
			Notice untrackedNotice = noticeRepository.save(new Notice("R26BK-UNT-" + suffix,
					Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE, now,
					Notice.CollectionStatus.READY, null, now));
			noticeIds.add(activeNotice.getId());
			noticeIds.add(endedNotice.getId());
			noticeIds.add(untrackedNotice.getId());

			String storageKey = "g2b-public/originals/test-" + suffix + ".pdf";
			Path attachmentPath = storageRoot.resolve(storageKey);
			Files.createDirectories(attachmentPath.getParent());
			byte[] fileBytes = "%PDF-1.6\ntracked-notice-test\n%%EOF".getBytes(StandardCharsets.UTF_8);
			Files.write(attachmentPath, fileBytes);

			NoticeVersion v1 = noticeVersionRepository.save(new NoticeVersion(activeNotice, 1, "000", "등록공고",
					"초기 공고", "공고기관", "수요기관", now, now.plusSeconds(7200), "https://www.g2b.go.kr/v1",
					storageKey, "meta-1", "snap-1", now));
			NoticeVersion v2 = noticeVersionRepository.save(new NoticeVersion(activeNotice, 2, "001", "정정공고",
					"정정 공고", "공고기관", "수요기관", now, now.plusSeconds(14400), "https://www.g2b.go.kr/v2",
					storageKey, "meta-2", "snap-2", now.plusSeconds(60)));
			NoticeAttachment v2Attachment = noticeAttachmentRepository.save(new NoticeAttachment(
					v2, "정정공고문.pdf", "https://www.g2b.go.kr/file/v2", storageKey, "a".repeat(64)));

			TrackedNotice ownerActive = trackedNoticeRepository.save(
					new TrackedNotice(ownerId, activeNotice.getId(), now, null));
			TrackedNotice ownerEnded = trackedNoticeRepository.save(
					new TrackedNotice(ownerId, endedNotice.getId(), now.plusSeconds(10), null));
			TrackedNotice ownerUntracked = trackedNoticeRepository.save(
					new TrackedNotice(ownerId, untrackedNotice.getId(), now.plusSeconds(20), now.plusSeconds(30)));
			trackedNoticeRepository.save(new TrackedNotice(otherId, endedNotice.getId(), now, null));

			// 1a. List tracked notices without status/cursor (verifies null enum/cursor binding on real MySQL)
			HttpResponse<String> allListResponse = send("/tracked-notices", "GET", null, ownerToken, null);
			assertThat(allListResponse.statusCode()).isEqualTo(200);
			JsonNode allListJson = json.readTree(allListResponse.body());
			assertThat(allListJson.path("items")).hasSize(2);
			assertThat(allListJson.path("items").get(0).path("trackedNoticeId").stringValue())
					.isEqualTo(ownerEnded.getId().toString());
			assertThat(allListJson.path("items").get(1).path("trackedNoticeId").stringValue())
					.isEqualTo(ownerActive.getId().toString());

			// 1b. List tracked notices with cursor only (status=null, cursor!=null)
			HttpResponse<String> cursorOnlyResponse = send(
					"/tracked-notices?cursor=" + ownerEnded.getId(), "GET", null, ownerToken, null);
			assertThat(cursorOnlyResponse.statusCode()).isEqualTo(200);
			JsonNode cursorOnlyJson = json.readTree(cursorOnlyResponse.body());
			assertThat(cursorOnlyJson.path("items")).hasSize(1);
			assertThat(cursorOnlyJson.path("items").get(0).path("trackedNoticeId").stringValue())
					.isEqualTo(ownerActive.getId().toString());

			// 1c. List tracked notices with status=ACTIVE and combined status+cursor
			HttpResponse<String> activeListResponse = send("/tracked-notices?status=ACTIVE", "GET", null, ownerToken, null);
			assertThat(activeListResponse.statusCode()).isEqualTo(200);
			JsonNode activeListJson = json.readTree(activeListResponse.body());
			assertThat(activeListJson.path("items")).hasSize(1);
			assertThat(activeListJson.path("items").get(0).path("trackedNoticeId").stringValue())
					.isEqualTo(ownerActive.getId().toString());
			assertThat(activeListJson.path("items").get(0).path("latestVersion").path("versionNumber").intValue())
					.isEqualTo(2);
			assertThat(activeListJson.path("items").get(0).path("latestVersion").path("attachments")).isEmpty();

			HttpResponse<String> activeWithCursorResponse = send(
					"/tracked-notices?status=ACTIVE&cursor=" + ownerEnded.getId(), "GET", null, ownerToken, null);
			assertThat(activeWithCursorResponse.statusCode()).isEqualTo(200);
			assertThat(json.readTree(activeWithCursorResponse.body()).path("items")).hasSize(1);

			HttpResponse<String> activeAfterCursorResponse = send(
					"/tracked-notices?status=ACTIVE&cursor=" + ownerActive.getId(), "GET", null, ownerToken, null);
			assertThat(activeAfterCursorResponse.statusCode()).isEqualTo(200);
			assertThat(json.readTree(activeAfterCursorResponse.body()).path("items")).isEmpty();

			// 2. Detail includes latest version attachments; untracked and non-owner return 404
			HttpResponse<String> detailResponse = send("/tracked-notices/" + ownerActive.getId(), "GET", null, ownerToken, null);
			assertThat(detailResponse.statusCode()).isEqualTo(200);
			JsonNode detailJson = json.readTree(detailResponse.body());
			assertThat(detailJson.path("latestVersion").path("id").stringValue()).isEqualTo(v2.getId().toString());
			assertThat(detailJson.path("latestVersion").path("attachments")).hasSize(1);
			assertThat(detailJson.path("latestVersion").path("attachments").get(0).path("fileName").stringValue())
					.isEqualTo("정정공고문.pdf");
			assertThat(send("/tracked-notices/" + ownerUntracked.getId(), "GET", null, ownerToken, null).statusCode())
					.isEqualTo(404);
			assertThat(send("/tracked-notices/" + ownerActive.getId(), "GET", null, otherToken, null).statusCode())
					.isEqualTo(404);

			// 3. Versions list + cursor pagination
			HttpResponse<String> versionsResponse = send(
					"/tracked-notices/" + ownerActive.getId() + "/versions", "GET", null, ownerToken, null);
			assertThat(versionsResponse.statusCode()).isEqualTo(200);
			JsonNode versionsJson = json.readTree(versionsResponse.body());
			assertThat(versionsJson.path("items")).hasSize(2);
			assertThat(versionsJson.path("items").get(0).path("versionNumber").intValue()).isEqualTo(2);
			assertThat(versionsJson.path("items").get(1).path("versionNumber").intValue()).isEqualTo(1);

			HttpResponse<String> pagedVersions = send(
					"/tracked-notices/" + ownerActive.getId() + "/versions?cursor=2", "GET", null, ownerToken, null);
			assertThat(pagedVersions.statusCode()).isEqualTo(200);
			assertThat(json.readTree(pagedVersions.body()).path("items")).hasSize(1);
			assertThat(json.readTree(pagedVersions.body()).path("items").get(0).path("id").stringValue())
					.isEqualTo(v1.getId().toString());

			// 4. Stored attachment download + ownership/version checks
			String downloadPath = "/tracked-notices/" + ownerActive.getId()
					+ "/versions/" + v2.getId() + "/attachments/" + v2Attachment.getId() + "/download";
			HttpResponse<byte[]> downloadResponse = sendBytes(downloadPath, ownerToken);
			assertThat(downloadResponse.statusCode()).isEqualTo(200);
			assertThat(downloadResponse.headers().firstValue("Content-Type")).hasValue("application/octet-stream");
			assertThat(downloadResponse.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
			assertThat(downloadResponse.headers().firstValue("Content-Disposition").orElse(""))
					.contains("attachment");
			assertThat(downloadResponse.body()).isEqualTo(fileBytes);

			String mismatchedVersionPath = "/tracked-notices/" + ownerActive.getId()
					+ "/versions/" + v1.getId() + "/attachments/" + v2Attachment.getId() + "/download";
			assertThat(sendBytes(mismatchedVersionPath, ownerToken).statusCode()).isEqualTo(404);
			assertThat(sendBytes(downloadPath, otherToken).statusCode()).isEqualTo(404);

			// 5. NoticeImport integration path (@User, UserRepository.findByIdForUpdate, GlobalExceptionHandler)
			HttpResponse<String> malformedImport = send("/tracked-notice-imports", "POST", "{", ownerToken, "bad-json-" + suffix);
			assertThat(malformedImport.statusCode()).isEqualTo(400);
			assertThat(json.readTree(malformedImport.body()).path("code").stringValue()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> missingKeyImport = send("/tracked-notice-imports", "POST",
					"{\"candidates\":[{\"noticeNumber\":\"R26BK01503660\",\"officialRevision\":\"001\"}]}",
					ownerToken, null);
			assertThat(missingKeyImport.statusCode()).isEqualTo(400);
			assertThat(json.readTree(missingKeyImport.body()).path("code").stringValue()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> unconfiguredImport = send("/tracked-notice-imports", "POST",
					"{\"candidates\":[{\"noticeNumber\":\"R26BK01503660\",\"officialRevision\":\"001\"}]}",
					ownerToken, "new-import-" + suffix);
			assertThat(unconfiguredImport.statusCode()).isEqualTo(503);
			assertThat(json.readTree(unconfiguredImport.body()).path("code").stringValue()).isEqualTo("G2B_NOT_CONFIGURED");

			String replayKey = "replay-" + suffix;
			String fingerprint = HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest("R26BK01503660:001".getBytes(StandardCharsets.UTF_8)));
			NoticeImport existingImport = noticeImportRepository.save(new NoticeImport(
					ownerId, NoticeImport.Status.QUEUED, replayKey, fingerprint, null, now, now));

			HttpResponse<String> replayedImport = send("/tracked-notice-imports", "POST",
					"{\"candidates\":[{\"noticeNumber\":\"R26BK01503660\",\"officialRevision\":\"001\"}]}",
					ownerToken, replayKey);
			assertThat(replayedImport.statusCode()).isEqualTo(202);
			assertThat(replayedImport.headers().firstValue("Location"))
					.hasValue("/api/v1/tracked-notice-imports/" + existingImport.getId());
			assertThat(json.readTree(replayedImport.body()).path("importId").stringValue())
					.isEqualTo(existingImport.getId().toString());

			HttpResponse<String> conflictImport = send("/tracked-notice-imports", "POST",
					"{\"candidates\":[{\"noticeNumber\":\"R26BK01503660\",\"officialRevision\":\"002\"}]}",
					ownerToken, replayKey);
			assertThat(conflictImport.statusCode()).isEqualTo(409);
			assertThat(json.readTree(conflictImport.body()).path("code").stringValue())
					.isEqualTo("IDEMPOTENCY_KEY_CONFLICT");

			HttpResponse<String> ownedImportResult = send(
					"/tracked-notice-imports/" + existingImport.getId(), "GET", null, ownerToken, null);
			assertThat(ownedImportResult.statusCode()).isEqualTo(200);
			assertThat(json.readTree(ownedImportResult.body()).path("status").stringValue()).isEqualTo("QUEUED");
			assertThat(json.readTree(ownedImportResult.body()).path("items").isNull()).isTrue();

			HttpResponse<String> foreignImportResult = send(
					"/tracked-notice-imports/" + existingImport.getId(), "GET", null, otherToken, null);
			assertThat(foreignImportResult.statusCode()).isEqualTo(404);
			assertThat(json.readTree(foreignImportResult.body()).path("code").stringValue())
					.isEqualTo("RESOURCE_NOT_FOUND");

			// 6. Global @User auth error handling outside user.controller (deleted DB user -> 401 ProblemDetail, not 500)
			jdbc.update("delete from notice_imports where user_id = ?", ownerId);
			jdbc.update("delete from tracked_notices where user_id = ?", ownerId);
			jdbc.update("delete from users where id = ?", ownerId);

			HttpResponse<String> deletedUserTracked = send("/tracked-notices", "GET", null, ownerToken, null);
			assertThat(deletedUserTracked.statusCode()).isEqualTo(401);
			assertThat(deletedUserTracked.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
			assertThat(json.readTree(deletedUserTracked.body()).path("code").stringValue()).isEqualTo("AUTH_REQUIRED");

			HttpResponse<String> deletedUserImport = send(
					"/tracked-notice-imports/" + existingImport.getId(), "GET", null, ownerToken, null);
			assertThat(deletedUserImport.statusCode()).isEqualTo(401);
			assertThat(deletedUserImport.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
			assertThat(json.readTree(deletedUserImport.body()).path("code").stringValue()).isEqualTo("AUTH_REQUIRED");
		} finally {
			if (ownerRedisKey != null) redisTemplate.delete(ownerRedisKey);
			if (otherRedisKey != null) redisTemplate.delete(otherRedisKey);
			if (ownerId != null) {
				jdbc.update("delete from notice_imports where user_id = ?", ownerId);
				jdbc.update("delete from tracked_notices where user_id = ?", ownerId);
			}
			if (otherId != null) {
				jdbc.update("delete from notice_imports where user_id = ?", otherId);
				jdbc.update("delete from tracked_notices where user_id = ?", otherId);
			}
			for (Long noticeId : noticeIds) {
				jdbc.update("delete a from notice_attachments a join notice_versions v on a.notice_version_id = v.id where v.notice_id = ?", noticeId);
				jdbc.update("delete from notice_versions where notice_id = ?", noticeId);
				jdbc.update("delete from notices where id = ?", noticeId);
			}
			jdbc.update("delete from users where email in (?, ?)", ownerEmail, otherEmail);
		}
	}

	@Test
	void untracksOwnedNoticesIdempotentlyWithOwnershipIsolation() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String ownerEmail = "untrack-owner-" + suffix + "@example.test";
		String otherEmail = "untrack-other-" + suffix + "@example.test";
		String password = "Test-Password1";
		String ownerRedisKey = null;
		String otherRedisKey = null;
		List<Long> noticeIds = new ArrayList<>();
		Long ownerId = null;
		Long otherId = null;
		try {
			ownerId = signup(ownerEmail, password);
			otherId = signup(otherEmail, password);
			ownerRedisKey = "bidpatch:auth:" + ownerId;
			otherRedisKey = "bidpatch:auth:" + otherId;
			String ownerToken = login(ownerEmail, password);
			String otherToken = login(otherEmail, password);

			Instant now = Instant.parse("2026-12-15T06:00:00Z");
			Notice activeNotice = noticeRepository.save(new Notice("R26BK-UA-" + suffix,
					Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE, now,
					Notice.CollectionStatus.READY, null, now));
			Notice endedNotice = noticeRepository.save(new Notice("R26BK-UE-" + suffix,
					Notice.ProcurementRoute.SERVICE, Notice.Status.ENDED, now,
					Notice.CollectionStatus.READY, null, now));
			noticeIds.addAll(List.of(activeNotice.getId(), endedNotice.getId()));

			TrackedNotice ownerActive = trackedNoticeRepository.save(
					new TrackedNotice(ownerId, activeNotice.getId(), now, null));
			TrackedNotice ownerEnded = trackedNoticeRepository.save(
					new TrackedNotice(ownerId, endedNotice.getId(), now.plusSeconds(1), null));
			TrackedNotice otherActive = trackedNoticeRepository.save(
					new TrackedNotice(otherId, activeNotice.getId(), now, null));
			TrackedNotice otherEnded = trackedNoticeRepository.save(
					new TrackedNotice(otherId, endedNotice.getId(), now, null));

			// 1. Single untrack on an ENDED notice + idempotent repeat + ownership isolation
			HttpResponse<String> singleEndedUntrack = send(
					"/tracked-notices/" + ownerEnded.getId(), "DELETE", null, ownerToken, null);
			assertThat(singleEndedUntrack.statusCode()).isEqualTo(204);
			assertThat(singleEndedUntrack.headers().firstValue("Cache-Control")).hasValue("no-store");

			Instant firstUntrackedAt = trackedNoticeRepository.findById(ownerEnded.getId()).orElseThrow().getUntrackedAt();
			assertThat(firstUntrackedAt).isNotNull();
			assertThat(send("/tracked-notices/" + ownerEnded.getId(), "GET", null, ownerToken, null).statusCode())
					.isEqualTo(404);
			assertThat(json.readTree(send("/tracked-notices?status=ENDED", "GET", null, ownerToken, null).body())
					.path("items")).isEmpty();

			HttpResponse<String> repeatSingleUntrack = send(
					"/tracked-notices/" + ownerEnded.getId(), "DELETE", null, ownerToken, null);
			assertThat(repeatSingleUntrack.statusCode()).isEqualTo(204);
			assertThat(trackedNoticeRepository.findById(ownerEnded.getId()).orElseThrow().getUntrackedAt())
					.isEqualTo(firstUntrackedAt);

			assertThat(send("/tracked-notices/" + otherEnded.getId(), "GET", null, otherToken, null).statusCode())
					.isEqualTo(200);

			// 2. Foreign or missing ID returns 404 RESOURCE_NOT_FOUND ProblemDetail
			HttpResponse<String> foreignDelete = send(
					"/tracked-notices/" + otherEnded.getId(), "DELETE", null, ownerToken, null);
			assertThat(foreignDelete.statusCode()).isEqualTo(404);
			assertThat(json.readTree(foreignDelete.body()).path("code").stringValue()).isEqualTo("RESOURCE_NOT_FOUND");

			HttpResponse<String> missingDelete = send("/tracked-notices/99999999", "DELETE", null, ownerToken, null);
			assertThat(missingDelete.statusCode()).isEqualTo(404);
			assertThat(json.readTree(missingDelete.body()).path("code").stringValue()).isEqualTo("RESOURCE_NOT_FOUND");

			// 3. Single untrack on ACTIVE notice + reactivation restores visibility
			HttpResponse<String> singleActiveUntrack = send(
					"/tracked-notices/" + ownerActive.getId(), "DELETE", null, ownerToken, null);
			assertThat(singleActiveUntrack.statusCode()).isEqualTo(204);
			assertThat(send("/tracked-notices/" + ownerActive.getId(), "GET", null, ownerToken, null).statusCode())
					.isEqualTo(404);
			assertThat(send("/tracked-notices/" + otherActive.getId(), "GET", null, otherToken, null).statusCode())
					.isEqualTo(200);

			TrackedNotice toReactivate = trackedNoticeRepository.findById(ownerActive.getId()).orElseThrow();
			toReactivate.resumeTracking(Instant.now());
			trackedNoticeRepository.save(toReactivate);
			assertThat(send("/tracked-notices/" + ownerActive.getId(), "GET", null, ownerToken, null).statusCode())
					.isEqualTo(200);

			// 4. Deleted account JWT returns 401 AUTH_REQUIRED ProblemDetail on DELETE
			jdbc.update("delete from tracked_notices where user_id = ?", ownerId);
			jdbc.update("delete from users where id = ?", ownerId);

			HttpResponse<String> deletedSingle = send(
					"/tracked-notices/" + ownerActive.getId(), "DELETE", null, ownerToken, null);
			assertThat(deletedSingle.statusCode()).isEqualTo(401);
			assertThat(deletedSingle.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
			assertThat(json.readTree(deletedSingle.body()).path("code").stringValue()).isEqualTo("AUTH_REQUIRED");
		} finally {
			if (ownerRedisKey != null) redisTemplate.delete(ownerRedisKey);
			if (otherRedisKey != null) redisTemplate.delete(otherRedisKey);
			if (ownerId != null) jdbc.update("delete from tracked_notices where user_id = ?", ownerId);
			if (otherId != null) jdbc.update("delete from tracked_notices where user_id = ?", otherId);
			for (Long noticeId : noticeIds) {
				jdbc.update("delete from notices where id = ?", noticeId);
			}
			jdbc.update("delete from users where email in (?, ?)", ownerEmail, otherEmail);
		}
	}

	private Long signup(String email, String password) throws Exception {
		assertThat(send("/auth/email-verifications", "POST", "{\"email\":\"" + email + "\"}", null, null)
				.statusCode()).isEqualTo(202);
		String code = EmailVerificationTestSupport.lastCodeSentTo(emailSender, email);
		HttpResponse<String> verified = send("/auth/email-verifications/verify", "POST",
				"{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}", null, null);
		assertThat(verified.statusCode()).isEqualTo(200);
		String verificationToken = json.readTree(verified.body()).path("verificationToken").stringValue();
		HttpResponse<String> response = send("/auth/signup", "POST",
				"{\"name\":\"테스트\",\"email\":\"" + email + "\",\"password\":\"" + password
						+ "\",\"verificationToken\":\"" + verificationToken + "\"}", null, null);
		assertThat(response.statusCode()).isEqualTo(201);
		return Long.valueOf(json.readTree(response.body()).path("user").path("id").stringValue());
	}

	private String login(String email, String password) throws Exception {
		HttpResponse<String> response = send("/auth/login", "POST",
				"{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", null, null);
		assertThat(response.statusCode()).isEqualTo(200);
		return json.readTree(response.body()).path("accessToken").stringValue();
	}

	private HttpResponse<String> send(
			String path,
			String method,
			String body,
			String token,
			String idempotencyKey
	) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
		if (token != null) request.header("Authorization", "Bearer " + token);
		if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
		if (body != null) request.header("Content-Type", "application/json");
		request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<byte[]> sendBytes(String path, String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
		if (token != null) request.header("Authorization", "Bearer " + token);
		return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
	}
}
