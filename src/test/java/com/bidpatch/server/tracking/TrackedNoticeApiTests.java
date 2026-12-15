package com.bidpatch.server.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"BIDPATCH_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
		"BIDPATCH_WEB_ORIGIN=https://bidpatch.test"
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

	@Test
	void queriesTrackedNoticesVersionsAttachmentsAndEnforcesGlobalUserAuth() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String ownerEmail = "owner-" + suffix + "@example.test";
		String otherEmail = "other-" + suffix + "@example.test";
		String password = "Test-Password1";
		String ownerRedisKey = null;
		String otherRedisKey = null;
		Long activeNoticeId = null;
		Long endedNoticeId = null;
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
			HttpResponse<String> meResponse = send("/users/me", "GET", null, ownerToken);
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
			activeNoticeId = activeNotice.getId();
			endedNoticeId = endedNotice.getId();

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
			TrackedNotice ownerEndedUntracked = trackedNoticeRepository.save(
					new TrackedNotice(ownerId, endedNotice.getId(), now, now.plusSeconds(30)));
			trackedNoticeRepository.save(new TrackedNotice(otherId, endedNotice.getId(), now, null));

			// 1. List tracked notices (excludes untracked and other users' rows)
			HttpResponse<String> listResponse = send("/tracked-notices?status=ACTIVE", "GET", null, ownerToken);
			assertThat(listResponse.statusCode()).isEqualTo(200);
			JsonNode listJson = json.readTree(listResponse.body());
			assertThat(listJson.path("items")).hasSize(1);
			assertThat(listJson.path("items").get(0).path("trackedNoticeId").stringValue())
					.isEqualTo(ownerActive.getId().toString());
			assertThat(listJson.path("items").get(0).path("latestVersion").path("versionNumber").intValue())
					.isEqualTo(2);
			assertThat(listJson.path("items").get(0).path("latestVersion").path("attachments")).isEmpty();

			// 2. Detail includes latest version attachments; untracked and non-owner return 404
			HttpResponse<String> detailResponse = send("/tracked-notices/" + ownerActive.getId(), "GET", null, ownerToken);
			assertThat(detailResponse.statusCode()).isEqualTo(200);
			JsonNode detailJson = json.readTree(detailResponse.body());
			assertThat(detailJson.path("latestVersion").path("id").stringValue()).isEqualTo(v2.getId().toString());
			assertThat(detailJson.path("latestVersion").path("attachments")).hasSize(1);
			assertThat(detailJson.path("latestVersion").path("attachments").get(0).path("fileName").stringValue())
					.isEqualTo("정정공고문.pdf");
			assertThat(send("/tracked-notices/" + ownerEndedUntracked.getId(), "GET", null, ownerToken).statusCode())
					.isEqualTo(404);
			assertThat(send("/tracked-notices/" + ownerActive.getId(), "GET", null, otherToken).statusCode())
					.isEqualTo(404);

			// 3. Versions list + cursor pagination
			HttpResponse<String> versionsResponse = send(
					"/tracked-notices/" + ownerActive.getId() + "/versions", "GET", null, ownerToken);
			assertThat(versionsResponse.statusCode()).isEqualTo(200);
			JsonNode versionsJson = json.readTree(versionsResponse.body());
			assertThat(versionsJson.path("items")).hasSize(2);
			assertThat(versionsJson.path("items").get(0).path("versionNumber").intValue()).isEqualTo(2);
			assertThat(versionsJson.path("items").get(1).path("versionNumber").intValue()).isEqualTo(1);

			HttpResponse<String> pagedVersions = send(
					"/tracked-notices/" + ownerActive.getId() + "/versions?cursor=2", "GET", null, ownerToken);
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

			// 5. Global @User auth error handling outside user.controller (deleted DB user -> 401 ProblemDetail, not 500)
			jdbc.update("delete from tracked_notices where user_id = ?", ownerId);
			jdbc.update("delete from users where id = ?", ownerId);
			HttpResponse<String> deletedUserResponse = send("/tracked-notices", "GET", null, ownerToken);
			assertThat(deletedUserResponse.statusCode()).isEqualTo(401);
			assertThat(deletedUserResponse.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
			assertThat(json.readTree(deletedUserResponse.body()).path("code").stringValue()).isEqualTo("AUTH_REQUIRED");
		} finally {
			if (ownerRedisKey != null) redisTemplate.delete(ownerRedisKey);
			if (otherRedisKey != null) redisTemplate.delete(otherRedisKey);
			if (ownerId != null) jdbc.update("delete from tracked_notices where user_id = ?", ownerId);
			if (otherId != null) jdbc.update("delete from tracked_notices where user_id = ?", otherId);
			if (activeNoticeId != null) {
				jdbc.update("delete a from notice_attachments a join notice_versions v on a.notice_version_id = v.id where v.notice_id = ?", activeNoticeId);
				jdbc.update("delete from notice_versions where notice_id = ?", activeNoticeId);
				jdbc.update("delete from notices where id = ?", activeNoticeId);
			}
			if (endedNoticeId != null) {
				jdbc.update("delete a from notice_attachments a join notice_versions v on a.notice_version_id = v.id where v.notice_id = ?", endedNoticeId);
				jdbc.update("delete from notice_versions where notice_id = ?", endedNoticeId);
				jdbc.update("delete from notices where id = ?", endedNoticeId);
			}
			jdbc.update("delete from users where email in (?, ?)", ownerEmail, otherEmail);
		}
	}

	private Long signup(String email, String password) throws Exception {
		HttpResponse<String> response = send("/auth/signup", "POST",
				"{\"name\":\"테스트\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", null);
		assertThat(response.statusCode()).isEqualTo(201);
		return Long.valueOf(json.readTree(response.body()).path("user").path("id").stringValue());
	}

	private String login(String email, String password) throws Exception {
		HttpResponse<String> response = send("/auth/login", "POST",
				"{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", null);
		assertThat(response.statusCode()).isEqualTo(200);
		return json.readTree(response.body()).path("accessToken").stringValue();
	}

	private HttpResponse<String> send(String path, String method, String body, String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
		if (token != null) request.header("Authorization", "Bearer " + token);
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
