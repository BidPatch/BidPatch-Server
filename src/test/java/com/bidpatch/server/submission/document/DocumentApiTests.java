package com.bidpatch.server.submission.document;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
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
		"BIDPATCH_WEB_ORIGIN=https://bidpatch.test",
		"bidpatch.documents.max-file-bytes=2048",
		"bidpatch.documents.max-notice-bytes=3072"
})
class DocumentApiTests {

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
	UserRepository userRepository;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	NoticeRepository noticeRepository;

	@Autowired
	TrackedNoticeRepository trackedNoticeRepository;

	@Autowired
	DocumentRepository documentRepository;

	@Test
	void uploadsListsReplacesDownloadsAndSoftDeletesPdfDocuments() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String password = "Test-Password1";
		User owner = userRepository.saveAndFlush(
				new User("서류소유자", "doc-owner-" + suffix + "@example.test", passwordEncoder.encode(password)));
		User other = userRepository.saveAndFlush(
				new User("다른사용자", "doc-other-" + suffix + "@example.test", passwordEncoder.encode(password)));
		String ownerRedisKey = "bidpatch:auth:" + owner.getId();
		String otherRedisKey = "bidpatch:auth:" + other.getId();
		List<Long> noticeIds = new ArrayList<>();
		List<Long> trackedIds = new ArrayList<>();

		try {
			String ownerToken = login(owner.getEmail(), password);
			String otherToken = login(other.getEmail(), password);

			Notice notice1 = noticeRepository.saveAndFlush(new Notice(
					"R26DOC1" + suffix, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
					Instant.now(), Notice.CollectionStatus.READY, null, Instant.now()));
			Notice notice2 = noticeRepository.saveAndFlush(new Notice(
					"R26DOC2" + suffix, Notice.ProcurementRoute.SERVICE, Notice.Status.ACTIVE,
					Instant.now(), Notice.CollectionStatus.READY, null, Instant.now()));
			noticeIds.add(notice1.getId());
			noticeIds.add(notice2.getId());

			TrackedNotice activeTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), notice1.getId(), Instant.now(), null));
			TrackedNotice untracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), notice2.getId(), Instant.now(), Instant.now()));
			TrackedNotice otherTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(other.getId(), notice1.getId(), Instant.now(), null));
			trackedIds.add(activeTracked.getId());
			trackedIds.add(untracked.getId());
			trackedIds.add(otherTracked.getId());

			String basePath = "/tracked-notices/" + activeTracked.getId() + "/documents";
			byte[] pdf1 = pdfBytes(1500, "first-proof");
			byte[] pdf2 = pdfBytes(1500, "second-proposal");
			byte[] pdf3 = pdfBytes(1550, "updated-proof");

			// 1. Auth enforcement across all 4 endpoints.
			assertThat(upload(basePath, null, "k-noauth", "a.pdf", pdf1, null).statusCode()).isEqualTo(401);
			assertThat(send(basePath, "GET", null).statusCode()).isEqualTo(401);
			assertThat(send(basePath + "/1", "DELETE", null).statusCode()).isEqualTo(401);
			assertThat(sendBytes(basePath + "/1/download", null).statusCode()).isEqualTo(401);

			// 2. Ownership & untracked isolation return 404 RESOURCE_NOT_FOUND.
			HttpResponse<String> otherUpload = upload(basePath, otherToken, "k-other", "a.pdf", pdf1, null);
			assertThat(otherUpload.statusCode()).isEqualTo(404);
			assertThat(json.readTree(otherUpload.body()).path("code").stringValue()).isEqualTo("RESOURCE_NOT_FOUND");
			assertThat(send(basePath, "GET", otherToken).statusCode()).isEqualTo(404);
			String untrackedPath = "/tracked-notices/" + untracked.getId() + "/documents";
			assertThat(upload(untrackedPath, ownerToken, "k-untracked", "a.pdf", pdf1, null).statusCode())
					.isEqualTo(404);
			assertThat(send(untrackedPath, "GET", ownerToken).statusCode()).isEqualTo(404);

			// 3. Input & PDF security validation.
			HttpResponse<String> missingKey = upload(basePath, ownerToken, null, "a.pdf", pdf1, null);
			assertThat(missingKey.statusCode()).isEqualTo(400);
			assertThat(json.readTree(missingKey.body()).path("code").stringValue()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> nonPdf = upload(basePath, ownerToken, "k-docx", "proposal.docx", pdf1, null);
			assertThat(nonPdf.statusCode()).isEqualTo(415);
			assertThat(json.readTree(nonPdf.body()).path("code").stringValue()).isEqualTo("UNSUPPORTED_FILE_TYPE");

			HttpResponse<String> fakePdf = upload(basePath, ownerToken, "k-fake", "fake.pdf",
					"plain text pretending to be pdf".getBytes(StandardCharsets.UTF_8), null);
			assertThat(fakePdf.statusCode()).isEqualTo(415);
			assertThat(json.readTree(fakePdf.body()).path("code").stringValue()).isEqualTo("UNSUPPORTED_FILE_TYPE");

			HttpResponse<String> emptyPdf = upload(basePath, ownerToken, "k-empty", "empty.pdf", new byte[0], null);
			assertThat(emptyPdf.statusCode()).isEqualTo(400);
			assertThat(json.readTree(emptyPdf.body()).path("code").stringValue()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> oversizedSingle = upload(basePath, ownerToken, "k-big", "big.pdf",
					pdfBytes(2049, "too-big"), null);
			assertThat(oversizedSingle.statusCode()).isEqualTo(413);
			assertThat(json.readTree(oversizedSingle.body()).path("code").stringValue()).isEqualTo("FILE_TOO_LARGE");

			// 4. Upload doc1 + idempotent replay + conflict.
			HttpResponse<String> uploaded1 = upload(basePath, ownerToken, "key-doc1", "실적증명서.pdf", pdf1, null);
			assertThat(uploaded1.statusCode()).isEqualTo(201);
			assertThat(uploaded1.headers().firstValue("Cache-Control")).hasValue("no-store");
			JsonNode doc1 = json.readTree(uploaded1.body()).path("document");
			String doc1Id = doc1.path("id").stringValue();
			assertThat(doc1Id).isNotBlank();
			assertThat(doc1.path("fileName").stringValue()).isEqualTo("실적증명서.pdf");
			assertThat(doc1.path("mediaType").stringValue()).isEqualTo("application/pdf");
			assertThat(doc1.path("sizeBytes").longValue()).isEqualTo(1500L);
			assertThat(doc1.path("replacesDocumentId").isNull()).isTrue();
			assertThat(doc1.path("isCurrent").booleanValue()).isTrue();
			assertThat(doc1.has("storageKey")).isFalse();
			assertThat(doc1.has("idempotencyKey")).isFalse();
			assertThat(doc1.has("requestFingerprint")).isFalse();

			HttpResponse<String> replayed1 = upload(basePath, ownerToken, "key-doc1", "실적증명서.pdf", pdf1, null);
			assertThat(replayed1.statusCode()).isEqualTo(201);
			assertThat(json.readTree(replayed1.body()).path("document").path("id").stringValue()).isEqualTo(doc1Id);
			assertThat(countFiles(activeTracked.getId())).isEqualTo(1);

			HttpResponse<String> conflict1 = upload(basePath, ownerToken, "key-doc1", "실적증명서.pdf", pdf2, null);
			assertThat(conflict1.statusCode()).isEqualTo(409);
			assertThat(json.readTree(conflict1.body()).path("code").stringValue()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");

			// 5. Upload doc2 (total 3000 <= 3072), then reject doc over total budget (3000 + 200 > 3072).
			HttpResponse<String> uploaded2 = upload(basePath, ownerToken, "key-doc2", "제안서.pdf", pdf2, null);
			assertThat(uploaded2.statusCode()).isEqualTo(201);
			String doc2Id = json.readTree(uploaded2.body()).path("document").path("id").stringValue();

			HttpResponse<String> overNoticeBudget = upload(basePath, ownerToken, "key-budget", "추가.pdf",
					pdfBytes(200, "extra"), null);
			assertThat(overNoticeBudget.statusCode()).isEqualTo(413);
			assertThat(json.readTree(overNoticeBudget.body()).path("code").stringValue()).isEqualTo("FILE_TOO_LARGE");

			// 6. Replace doc1 (1500 -> 1550, projected total 3050 <= 3072 -> succeeds).
			HttpResponse<String> uploaded3 = upload(basePath, ownerToken, "key-doc3", "실적증명서_보완.pdf", pdf3, doc1Id);
			assertThat(uploaded3.statusCode()).isEqualTo(201);
			JsonNode doc3 = json.readTree(uploaded3.body()).path("document");
			String doc3Id = doc3.path("id").stringValue();
			assertThat(doc3.path("replacesDocumentId").stringValue()).isEqualTo(doc1Id);
			assertThat(doc3.path("isCurrent").booleanValue()).isTrue();

			// Idempotent retry of an already-completed replacement still replays doc3 instead of 409.
			HttpResponse<String> replayed3 = upload(basePath, ownerToken, "key-doc3", "실적증명서_보완.pdf", pdf3, doc1Id);
			assertThat(replayed3.statusCode()).isEqualTo(201);
			assertThat(json.readTree(replayed3.body()).path("document").path("id").stringValue()).isEqualTo(doc3Id);

			// Replacing already-superseded doc1 returns 409 DOCUMENT_NOT_CURRENT.
			HttpResponse<String> duplicateReplace = upload(basePath, ownerToken, "key-dup-replace",
					"재보완.pdf", pdfBytes(100, "dup"), doc1Id);
			assertThat(duplicateReplace.statusCode()).isEqualTo(409);
			assertThat(json.readTree(duplicateReplace.body()).path("code").stringValue())
					.isEqualTo("DOCUMENT_NOT_CURRENT");

			// Replacing another tracked notice's document returns 404 RESOURCE_NOT_FOUND.
			HttpResponse<String> otherDocUpload = upload(
					"/tracked-notices/" + otherTracked.getId() + "/documents",
					otherToken, "key-other-doc", "남의문서.pdf", pdfBytes(100, "other"), null);
			assertThat(otherDocUpload.statusCode()).isEqualTo(201);
			String otherDocId = json.readTree(otherDocUpload.body()).path("document").path("id").stringValue();
			HttpResponse<String> crossReplace = upload(basePath, ownerToken, "key-cross-replace",
					"교차.pdf", pdfBytes(100, "cross"), otherDocId);
			assertThat(crossReplace.statusCode()).isEqualTo(404);

			// 7. List with cursor pagination & isCurrent check.
			assertThat(send(basePath + "?limit=0", "GET", ownerToken).statusCode()).isEqualTo(400);
			assertThat(send(basePath + "?limit=101", "GET", ownerToken).statusCode()).isEqualTo(400);
			HttpResponse<String> page1Response = send(basePath + "?limit=2", "GET", ownerToken);
			assertThat(page1Response.statusCode()).isEqualTo(200);
			JsonNode page1 = json.readTree(page1Response.body());
			assertThat(page1.path("items")).hasSize(2);
			assertThat(page1.path("items").get(0).path("id").stringValue()).isEqualTo(doc3Id);
			assertThat(page1.path("items").get(0).path("isCurrent").booleanValue()).isTrue();
			assertThat(page1.path("items").get(1).path("id").stringValue()).isEqualTo(doc2Id);
			assertThat(page1.path("items").get(1).path("isCurrent").booleanValue()).isTrue();
			String cursor = page1.path("nextCursor").stringValue();
			assertThat(cursor).isEqualTo(doc2Id);

			HttpResponse<String> page2Response = send(basePath + "?limit=2&cursor=" + cursor, "GET", ownerToken);
			assertThat(page2Response.statusCode()).isEqualTo(200);
			JsonNode page2 = json.readTree(page2Response.body());
			assertThat(page2.path("items")).hasSize(1);
			assertThat(page2.path("items").get(0).path("id").stringValue()).isEqualTo(doc1Id);
			assertThat(page2.path("items").get(0).path("isCurrent").booleanValue()).isFalse();
			assertThat(page2.path("nextCursor").isNull()).isTrue();

			// 8. Download doc3 streams exact bytes with safe headers; other user gets 404.
			HttpResponse<byte[]> downloaded = sendBytes(basePath + "/" + doc3Id + "/download", ownerToken);
			assertThat(downloaded.statusCode()).isEqualTo(200);
			assertThat(downloaded.headers().firstValue("Cache-Control")).hasValue("no-store");
			assertThat(downloaded.headers().firstValue("Content-Type")).hasValue("application/octet-stream");
			assertThat(downloaded.headers().firstValue("Content-Length")).hasValue(String.valueOf(pdf3.length));
			assertThat(downloaded.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
			assertThat(downloaded.headers().firstValue("Content-Disposition").orElse(""))
					.contains("attachment")
					.contains("filename*=UTF-8''");
			assertThat(downloaded.body()).isEqualTo(pdf3);
			assertThat(sendBytes(basePath + "/" + doc3Id + "/download", otherToken).statusCode()).isEqualTo(404);

			// 9. Soft delete doc3 -> idempotent 204, no revival of doc1, download blocked, physical file preserved.
			Document doc3EntityBefore = documentRepository.findById(Long.valueOf(doc3Id)).orElseThrow();
			Path doc3DiskPath = storageRoot.resolve(doc3EntityBefore.getStorageKey());
			assertThat(Files.exists(doc3DiskPath)).isTrue();

			HttpResponse<String> deleted = send(basePath + "/" + doc3Id, "DELETE", ownerToken);
			assertThat(deleted.statusCode()).isEqualTo(204);
			Instant firstDeletedAt = documentRepository.findById(Long.valueOf(doc3Id)).orElseThrow().getDeletedAt();
			assertThat(firstDeletedAt).isNotNull();

			HttpResponse<String> deletedAgain = send(basePath + "/" + doc3Id, "DELETE", ownerToken);
			assertThat(deletedAgain.statusCode()).isEqualTo(204);
			assertThat(documentRepository.findById(Long.valueOf(doc3Id)).orElseThrow().getDeletedAt())
					.isEqualTo(firstDeletedAt);

			assertThat(sendBytes(basePath + "/" + doc3Id + "/download", ownerToken).statusCode()).isEqualTo(404);
			assertThat(Files.exists(doc3DiskPath)).isTrue();

			HttpResponse<String> afterDeleteList = send(basePath, "GET", ownerToken);
			JsonNode afterItems = json.readTree(afterDeleteList.body()).path("items");
			assertThat(afterItems).hasSize(2);
			assertThat(afterItems.get(0).path("id").stringValue()).isEqualTo(doc2Id);
			assertThat(afterItems.get(0).path("isCurrent").booleanValue()).isTrue();
			assertThat(afterItems.get(1).path("id").stringValue()).isEqualTo(doc1Id);
			assertThat(afterItems.get(1).path("isCurrent").booleanValue()).isFalse();

			// Cannot replace deleted doc3.
			HttpResponse<String> replaceDeleted = upload(basePath, ownerToken, "key-replace-del",
					"삭제교체.pdf", pdfBytes(100, "del"), doc3Id);
			assertThat(replaceDeleted.statusCode()).isEqualTo(409);
			assertThat(json.readTree(replaceDeleted.body()).path("code").stringValue())
					.isEqualTo("DOCUMENT_NOT_CURRENT");
		} finally {
			redisTemplate.delete(ownerRedisKey);
			redisTemplate.delete(otherRedisKey);
			for (Long trackedId : trackedIds) {
				jdbc.update("update documents set replaces_document_id = null where tracked_notice_id = ?", trackedId);
				jdbc.update("delete from documents where tracked_notice_id = ?", trackedId);
				jdbc.update("delete from tracked_notices where id = ?", trackedId);
			}
			for (Long noticeId : noticeIds) {
				jdbc.update("delete from notices where id = ?", noticeId);
			}
			jdbc.update("delete from users where id in (?, ?)", owner.getId(), other.getId());
		}
	}

	private long countFiles(Long trackedNoticeId) throws Exception {
		Path dir = storageRoot.resolve("user-documents").resolve(trackedNoticeId.toString());
		if (!Files.exists(dir)) {
			return 0L;
		}
		try (Stream<Path> stream = Files.list(dir)) {
			return stream.count();
		}
	}

	private String login(String email, String password) throws Exception {
		String body = """
				{"email":"%s","password":"%s"}
				""".formatted(email, password);
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).isEqualTo(200);
		return json.readTree(response.body()).path("accessToken").stringValue();
	}

	private HttpResponse<String> upload(
			String path,
			String token,
			String idempotencyKey,
			String fileName,
			byte[] content,
			String replacesDocumentId
	) throws Exception {
		String boundary = "----BidPatchBoundary" + UUID.randomUUID().toString().replace("-", "");
		ByteArrayOutputStream payload = new ByteArrayOutputStream();
		if (replacesDocumentId != null) {
			payload.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
			payload.write("Content-Disposition: form-data; name=\"replacesDocumentId\"\r\n\r\n"
					.getBytes(StandardCharsets.UTF_8));
			payload.write((replacesDocumentId + "\r\n").getBytes(StandardCharsets.UTF_8));
		}
		payload.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
		payload.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n")
				.getBytes(StandardCharsets.UTF_8));
		payload.write("Content-Type: application/pdf\r\n\r\n".getBytes(StandardCharsets.UTF_8));
		payload.write(content);
		payload.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.header("Content-Type", "multipart/form-data; boundary=" + boundary)
				.POST(HttpRequest.BodyPublishers.ofByteArray(payload.toByteArray()));
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		if (idempotencyKey != null) {
			builder.header("Idempotency-Key", idempotencyKey);
		}
		return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> send(String path, String method, String token) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.method(method, HttpRequest.BodyPublishers.noBody());
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<byte[]> sendBytes(String path, String token) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.GET();
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
	}

	private static byte[] pdfBytes(int size, String marker) {
		byte[] bytes = new byte[size];
		byte[] header = ("%PDF-1.7\n%" + marker + "\n").getBytes(StandardCharsets.UTF_8);
		System.arraycopy(header, 0, bytes, 0, Math.min(header.length, size));
		for (int i = header.length; i < size; i++) {
			bytes[i] = (byte) ('0' + (i % 10));
		}
		return bytes;
	}
}
