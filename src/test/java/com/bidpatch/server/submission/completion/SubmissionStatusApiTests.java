package com.bidpatch.server.submission.completion;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import com.bidpatch.server.submission.completion.repository.SubmissionMarkRepository;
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
class SubmissionStatusApiTests {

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
	UserRepository userRepository;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	NoticeRepository noticeRepository;

	@Autowired
	NoticeVersionRepository noticeVersionRepository;

	@Autowired
	TrackedNoticeRepository trackedNoticeRepository;

	@Autowired
	ChecklistRepository checklistRepository;

	@Autowired
	SubmissionMarkRepository submissionMarkRepository;

	@Test
	void markPersistsAcrossSameOfficialRevisionAndResetsOnNewOfficialRevision() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			Instant now = Instant.parse("2026-12-18T02:00:00Z");
			String email = "sub-e2e-" + UUID.randomUUID() + "@example.com";
			User user = saveUser("제출테스터", email, "password-1234");
			userIds.add(user.getId());
			String token = login(email, "password-1234");

			Notice notice = saveNotice("R26BK-SUB-" + UUID.randomUUID().toString().substring(0, 8), now);
			noticeIds.add(notice.getId());
			TrackedNotice tracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(user.getId(), notice.getId(), now, null));

			NoticeVersion v1 = saveVersion(notice, 1, "000", now);
			saveReadyChecklist(v1, List.of(
					new SubmissionUnit(UnitCode.JOINT_AGREEMENT, "공동수급협정서", "공동수급으로 참여하는 경우",
							List.of(new NoticeEvidence(v1.getId(), null, "공고문 2쪽", "공동수급협정서 제출"))),
					new SubmissionUnit(UnitCode.PRICE_BID, "가격입찰서", null,
							List.of(new NoticeEvidence(v1.getId(), null, "공고문 3쪽", "가격입찰서 전자제출")))
			), now);

			// 1. 초기 조회 (미표시 상태)
			HttpResponse<String> initialGet = get(
					"/tracked-notices/" + tracked.getId() + "/submission-statuses", token);
			assertThat(initialGet.statusCode()).isEqualTo(200);
			assertThat(initialGet.headers().firstValue("Cache-Control")).contains("no-store");
			JsonNode initialBody = json.readTree(initialGet.body());
			assertThat(initialBody.path("noticeVersionId").asString()).isEqualTo(v1.getId().toString());
			assertThat(initialBody.path("officialRevision").asString()).isEqualTo("000");
			assertThat(initialBody.path("checklistStatus").asString()).isEqualTo("READY");
			assertThat(initialBody.path("items")).hasSize(2);
			assertThat(initialBody.path("items").get(0).path("unitCode").asString()).isEqualTo("JOINT_AGREEMENT");
			assertThat(initialBody.path("items").get(0).path("markedSubmitted").asBoolean()).isFalse();
			assertThat(initialBody.path("items").get(0).path("markSource").isNull()).isTrue();
			assertThat(initialBody.path("items").get(0).path("markedAt").isNull()).isTrue();

			// 2. JOINT_AGREEMENT 제출 완료 표시
			String guardedPath = "/tracked-notices/" + tracked.getId()
					+ "/submission-statuses/JOINT_AGREEMENT?requireLatest=true";
			HttpResponse<String> markRes = put(
					guardedPath,
					"{\"noticeVersionId\":\"" + v1.getId() + "\",\"markedSubmitted\":true}",
					token
			);
			assertThat(markRes.statusCode()).isEqualTo(200);
			assertThat(markRes.headers().firstValue("Cache-Control")).contains("no-store");
			JsonNode markBody = json.readTree(markRes.body());
			assertThat(markBody.path("noticeVersionId").asString()).isEqualTo(v1.getId().toString());
			assertThat(markBody.path("officialRevision").asString()).isEqualTo("000");
			assertThat(markBody.path("item").path("unitCode").asString()).isEqualTo("JOINT_AGREEMENT");
			assertThat(markBody.path("item").path("label").asString()).isEqualTo("공동수급협정서");
			assertThat(markBody.path("item").path("applicability").asString()).isEqualTo("공동수급으로 참여하는 경우");
			assertThat(markBody.path("item").path("markedSubmitted").asBoolean()).isTrue();
			assertThat(markBody.path("item").path("markSource").asString()).isEqualTo("USER_REPORTED");
			String firstMarkedAt = markBody.path("item").path("markedAt").asString();
			assertThat(Instant.parse(firstMarkedAt)).isNotNull();

			// 3. 같은 true 재요청 -> 기존 markedAt 유지 (멱등)
			Thread.sleep(20);
			HttpResponse<String> repeatMarkRes = put(
					"/tracked-notices/" + tracked.getId() + "/submission-statuses/JOINT_AGREEMENT",
					"{\"noticeVersionId\":\"" + v1.getId() + "\",\"markedSubmitted\":true}",
					token
			);
			assertThat(repeatMarkRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(repeatMarkRes.body()).path("item").path("markedAt").asString())
					.isEqualTo(firstMarkedAt);

			// 4. 같은 공식 차수("000")의 새 스냅샷 V2 -> 표시 유지
			NoticeVersion v2SameRev = saveVersion(notice, 2, "000", now.plusSeconds(60));
			saveReadyChecklist(v2SameRev, List.of(
					new SubmissionUnit(UnitCode.JOINT_AGREEMENT, "공동수급협정서", "공동수급으로 참여하는 경우",
							List.of(new NoticeEvidence(v2SameRev.getId(), null, "공고문 2쪽", "공동수급협정서 제출"))),
					new SubmissionUnit(UnitCode.PRICE_BID, "가격입찰서", null,
							List.of(new NoticeEvidence(v2SameRev.getId(), null, "공고문 3쪽", "가격입찰서 전자제출")))
			), now.plusSeconds(60));

			// 조회 후 새 버전이 저장됐다면 같은 공식 차수라도 이전 화면에서 해제할 수 없다.
			HttpResponse<String> staleClear = put(guardedPath,
					"{\"noticeVersionId\":\"" + v1.getId() + "\",\"markedSubmitted\":false}", token);
			assertThat(staleClear.statusCode()).isEqualTo(409);
			assertThat(json.readTree(staleClear.body()).path("code").asString()).isEqualTo("SUBMISSION_CHANGED");

			HttpResponse<String> v2Get = get(
					"/tracked-notices/" + tracked.getId() + "/submission-statuses?noticeVersionId=" + v2SameRev.getId(),
					token);
			assertThat(v2Get.statusCode()).isEqualTo(200);
			JsonNode v2Body = json.readTree(v2Get.body());
			assertThat(v2Body.path("noticeVersionId").asString()).isEqualTo(v2SameRev.getId().toString());
			assertThat(v2Body.path("officialRevision").asString()).isEqualTo("000");
			assertThat(v2Body.path("items").get(0).path("markedSubmitted").asBoolean()).isTrue();
			assertThat(v2Body.path("items").get(0).path("markedAt").asString()).isEqualTo(firstMarkedAt);
			assertThat(v2Body.path("items").get(1).path("markedSubmitted").asBoolean()).isFalse();

			// 5. 새 공식 차수("001")의 정정 버전 V3 -> 제출 여부 미확인으로 시작
			NoticeVersion v3NewRev = saveVersion(notice, 3, "001", now.plusSeconds(120));
			saveReadyChecklist(v3NewRev, List.of(
					new SubmissionUnit(UnitCode.JOINT_AGREEMENT, "공동수급협정서", "공동수급으로 참여하는 경우",
							List.of(new NoticeEvidence(v3NewRev.getId(), null, "공고문 2쪽", "정정 차수 협정서 재제출"))),
					new SubmissionUnit(UnitCode.PROPOSAL, "기술제안서", null,
							List.of(new NoticeEvidence(v3NewRev.getId(), null, "공고문 4쪽", "제안서 전자제출")))
			), now.plusSeconds(120));

			HttpResponse<String> staleMark = put(guardedPath,
					"{\"noticeVersionId\":\"" + v2SameRev.getId() + "\",\"markedSubmitted\":true}", token);
			assertThat(staleMark.statusCode()).isEqualTo(409);
			assertThat(json.readTree(staleMark.body()).path("code").asString()).isEqualTo("SUBMISSION_CHANGED");

			HttpResponse<String> v3Get = get(
					"/tracked-notices/" + tracked.getId() + "/submission-statuses", token);
			assertThat(v3Get.statusCode()).isEqualTo(200);
			JsonNode v3Body = json.readTree(v3Get.body());
			assertThat(v3Body.path("noticeVersionId").asString()).isEqualTo(v3NewRev.getId().toString());
			assertThat(v3Body.path("officialRevision").asString()).isEqualTo("001");
			assertThat(v3Body.path("items").get(0).path("markedSubmitted").asBoolean()).isFalse();
			assertThat(v3Body.path("items").get(1).path("unitCode").asString()).isEqualTo("PROPOSAL");
			assertThat(v3Body.path("items").get(1).path("markedSubmitted").asBoolean()).isFalse();

			// 6. V1("000") 표시 취소 -> DB 행 삭제 및 idempotent false 확인
			HttpResponse<String> unmarkRes = put(
					"/tracked-notices/" + tracked.getId() + "/submission-statuses/JOINT_AGREEMENT",
					"{\"noticeVersionId\":\"" + v1.getId() + "\",\"markedSubmitted\":false}",
					token
			);
			assertThat(unmarkRes.statusCode()).isEqualTo(200);
			JsonNode unmarkBody = json.readTree(unmarkRes.body());
			assertThat(unmarkBody.path("item").path("markedSubmitted").asBoolean()).isFalse();
			assertThat(unmarkBody.path("item").path("markSource").isNull()).isTrue();
			assertThat(unmarkBody.path("item").path("markedAt").isNull()).isTrue();
			assertThat(submissionMarkRepository.findById(
					new SubmissionMarkId(tracked.getId(), "000", "JOINT_AGREEMENT"))).isEmpty();

			HttpResponse<String> unmarkAgainRes = put(
					"/tracked-notices/" + tracked.getId() + "/submission-statuses/JOINT_AGREEMENT",
					"{\"noticeVersionId\":\"" + v1.getId() + "\",\"markedSubmitted\":false}",
					token
			);
			assertThat(unmarkAgainRes.statusCode()).isEqualTo(200);
			assertThat(json.readTree(unmarkAgainRes.body()).path("item").path("markedSubmitted").asBoolean()).isFalse();
		} finally {
			cleanup(userIds, noticeIds);
		}
	}

	@Test
	void getHandlesMissingVersionUnconfirmedRevisionAndUnreadyChecklist() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			Instant now = Instant.parse("2026-12-18T02:10:00Z");
			String email = "sub-states-" + UUID.randomUUID() + "@example.com";
			User user = saveUser("상태테스터", email, "password-1234");
			userIds.add(user.getId());
			String token = login(email, "password-1234");

			// 1. 공고 버전 미수집 상태 -> 모두 null + 빈 배열
			Notice collectingNotice = saveNotice("R26BK-SNV-" + UUID.randomUUID().toString().substring(0, 8), now);
			noticeIds.add(collectingNotice.getId());
			TrackedNotice collectingTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(user.getId(), collectingNotice.getId(), now, null));

			HttpResponse<String> noVersionRes = get(
					"/tracked-notices/" + collectingTracked.getId() + "/submission-statuses", token);
			assertThat(noVersionRes.statusCode()).isEqualTo(200);
			JsonNode noVersionBody = json.readTree(noVersionRes.body());
			assertThat(noVersionBody.path("noticeVersionId").isNull()).isTrue();
			assertThat(noVersionBody.path("officialRevision").isNull()).isTrue();
			assertThat(noVersionBody.path("checklistStatus").isNull()).isTrue();
			assertThat(noVersionBody.path("items")).isEmpty();

			// 2. 공식 차수 미확인 + READY 체크리스트 -> items 빈 배열, PUT은 409 OFFICIAL_REVISION_REQUIRED
			Notice noRevNotice = saveNotice("R26BK-SNR-" + UUID.randomUUID().toString().substring(0, 8), now);
			noticeIds.add(noRevNotice.getId());
			TrackedNotice noRevTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(user.getId(), noRevNotice.getId(), now, null));
			NoticeVersion noRevVersion = saveVersion(noRevNotice, 1, null, now);
			saveReadyChecklist(noRevVersion, List.of(
					new SubmissionUnit(UnitCode.PRICE_BID, "가격입찰서", null,
							List.of(new NoticeEvidence(noRevVersion.getId(), null, "1쪽", "가격입찰서")))
			), now);

			HttpResponse<String> noRevGet = get(
					"/tracked-notices/" + noRevTracked.getId() + "/submission-statuses", token);
			assertThat(noRevGet.statusCode()).isEqualTo(200);
			JsonNode noRevBody = json.readTree(noRevGet.body());
			assertThat(noRevBody.path("officialRevision").isNull()).isTrue();
			assertThat(noRevBody.path("checklistStatus").asString()).isEqualTo("READY");
			assertThat(noRevBody.path("items")).isEmpty();

			HttpResponse<String> noRevPut = put(
					"/tracked-notices/" + noRevTracked.getId() + "/submission-statuses/PRICE_BID",
					"{\"noticeVersionId\":\"" + noRevVersion.getId() + "\",\"markedSubmitted\":true}",
					token
			);
			assertThat(noRevPut.statusCode()).isEqualTo(409);
			assertThat(json.readTree(noRevPut.body()).path("code").asString()).isEqualTo("OFFICIAL_REVISION_REQUIRED");

			// 3. 체크리스트 미완료(QUEUED) -> items 빈 배열, PUT은 409 CHECKLIST_NOT_READY
			Notice queuedNotice = saveNotice("R26BK-SQC-" + UUID.randomUUID().toString().substring(0, 8), now);
			noticeIds.add(queuedNotice.getId());
			TrackedNotice queuedTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(user.getId(), queuedNotice.getId(), now, null));
			NoticeVersion queuedVersion = saveVersion(queuedNotice, 1, "000", now);
			checklistRepository.saveAndFlush(Checklist.queued(queuedVersion, now));

			HttpResponse<String> queuedGet = get(
					"/tracked-notices/" + queuedTracked.getId() + "/submission-statuses", token);
			assertThat(queuedGet.statusCode()).isEqualTo(200);
			JsonNode queuedBody = json.readTree(queuedGet.body());
			assertThat(queuedBody.path("officialRevision").asString()).isEqualTo("000");
			assertThat(queuedBody.path("checklistStatus").asString()).isEqualTo("QUEUED");
			assertThat(queuedBody.path("items")).isEmpty();

			HttpResponse<String> queuedPut = put(
					"/tracked-notices/" + queuedTracked.getId() + "/submission-statuses/PRICE_BID",
					"{\"noticeVersionId\":\"" + queuedVersion.getId() + "\",\"markedSubmitted\":true}",
					token
			);
			assertThat(queuedPut.statusCode()).isEqualTo(409);
			assertThat(json.readTree(queuedPut.body()).path("code").asString()).isEqualTo("CHECKLIST_NOT_READY");
		} finally {
			cleanup(userIds, noticeIds);
		}
	}

	@Test
	void enforcesAuthOwnershipValidationAndNotFoundErrors() throws Exception {
		List<Long> userIds = new ArrayList<>();
		List<Long> noticeIds = new ArrayList<>();
		try {
			Instant now = Instant.parse("2026-12-18T02:20:00Z");
			String ownerEmail = "sub-owner-" + UUID.randomUUID() + "@example.com";
			String otherEmail = "sub-other-" + UUID.randomUUID() + "@example.com";
			User owner = saveUser("소유자", ownerEmail, "password-1234");
			User other = saveUser("타인", otherEmail, "password-1234");
			userIds.add(owner.getId());
			userIds.add(other.getId());
			String ownerToken = login(ownerEmail, "password-1234");
			String otherToken = login(otherEmail, "password-1234");

			Notice noticeA = saveNotice("R26BK-SA-" + UUID.randomUUID().toString().substring(0, 8), now);
			Notice noticeB = saveNotice("R26BK-SB-" + UUID.randomUUID().toString().substring(0, 8), now);
			noticeIds.add(noticeA.getId());
			noticeIds.add(noticeB.getId());

			TrackedNotice activeTracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), noticeA.getId(), now, null));
			TrackedNotice untracked = trackedNoticeRepository.saveAndFlush(
					new TrackedNotice(owner.getId(), noticeB.getId(), now, now.plusSeconds(10)));

			NoticeVersion versionA = saveVersion(noticeA, 1, "000", now);
			NoticeVersion versionB = saveVersion(noticeB, 1, "000", now);
			saveReadyChecklist(versionA, List.of(
					new SubmissionUnit(UnitCode.PRICE_BID, "가격입찰서", null,
							List.of(new NoticeEvidence(versionA.getId(), null, "1쪽", "가격입찰서")))
			), now);

			// 미인증 -> 401
			HttpResponse<String> unauthGet = get(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses", null);
			assertThat(unauthGet.statusCode()).isEqualTo(401);

			HttpResponse<String> unauthPut = put(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses/PRICE_BID",
					"{\"noticeVersionId\":\"" + versionA.getId() + "\",\"markedSubmitted\":true}",
					null
			);
			assertThat(unauthPut.statusCode()).isEqualTo(401);

			// 타인 소유 -> 404
			HttpResponse<String> otherGet = get(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses", otherToken);
			assertThat(otherGet.statusCode()).isEqualTo(404);
			assertThat(json.readTree(otherGet.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			HttpResponse<String> otherPut = put(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses/PRICE_BID",
					"{\"noticeVersionId\":\"" + versionA.getId() + "\",\"markedSubmitted\":true}",
					otherToken
			);
			assertThat(otherPut.statusCode()).isEqualTo(404);
			assertThat(json.readTree(otherPut.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			// 추적 해제된 공고 -> 404
			HttpResponse<String> untrackedGet = get(
					"/tracked-notices/" + untracked.getId() + "/submission-statuses", ownerToken);
			assertThat(untrackedGet.statusCode()).isEqualTo(404);

			// 다른 공고의 버전 -> 404
			HttpResponse<String> foreignVersionGet = get(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses?noticeVersionId=" + versionB.getId(),
					ownerToken);
			assertThat(foreignVersionGet.statusCode()).isEqualTo(404);

			HttpResponse<String> foreignVersionPut = put(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses/PRICE_BID",
					"{\"noticeVersionId\":\"" + versionB.getId() + "\",\"markedSubmitted\":true}",
					ownerToken
			);
			assertThat(foreignVersionPut.statusCode()).isEqualTo(404);
			assertThat(json.readTree(foreignVersionPut.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			// 해당 버전에 없는 unitCode (다른 enum / 알 수 없는 코드) -> 404
			HttpResponse<String> absentEnumPut = put(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses/PROPOSAL",
					"{\"noticeVersionId\":\"" + versionA.getId() + "\",\"markedSubmitted\":true}",
					ownerToken
			);
			assertThat(absentEnumPut.statusCode()).isEqualTo(404);
			assertThat(json.readTree(absentEnumPut.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			HttpResponse<String> unknownCodePut = put(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses/UNKNOWN_UNIT",
					"{\"noticeVersionId\":\"" + versionA.getId() + "\",\"markedSubmitted\":true}",
					ownerToken
			);
			assertThat(unknownCodePut.statusCode()).isEqualTo(404);
			assertThat(json.readTree(unknownCodePut.body()).path("code").asString()).isEqualTo("RESOURCE_NOT_FOUND");

			// 잘못된 요청 본문 / 파라미터 -> 400 INVALID_REQUEST
			HttpResponse<String> badBodyPut = put(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses/PRICE_BID",
					"{\"noticeVersionId\":\"abc\",\"markedSubmitted\":true}",
					ownerToken
			);
			assertThat(badBodyPut.statusCode()).isEqualTo(400);
			assertThat(json.readTree(badBodyPut.body()).path("code").asString()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> missingBoolPut = put(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses/PRICE_BID",
					"{\"noticeVersionId\":\"" + versionA.getId() + "\"}",
					ownerToken
			);
			assertThat(missingBoolPut.statusCode()).isEqualTo(400);
			assertThat(json.readTree(missingBoolPut.body()).path("code").asString()).isEqualTo("INVALID_REQUEST");

			HttpResponse<String> badQueryGet = get(
					"/tracked-notices/" + activeTracked.getId() + "/submission-statuses?noticeVersionId=0",
					ownerToken);
			assertThat(badQueryGet.statusCode()).isEqualTo(400);
			assertThat(json.readTree(badQueryGet.body()).path("code").asString()).isEqualTo("INVALID_REQUEST");
		} finally {
			cleanup(userIds, noticeIds);
		}
	}

	private Notice saveNotice(String noticeNumber, Instant now) {
		return noticeRepository.saveAndFlush(new Notice(
				noticeNumber,
				Notice.ProcurementRoute.SERVICE,
				Notice.Status.ACTIVE,
				now,
				Notice.CollectionStatus.READY,
				null,
				null
		));
	}

	private NoticeVersion saveVersion(Notice notice, int versionNumber, String officialRevision, Instant now) {
		return noticeVersionRepository.saveAndFlush(new NoticeVersion(
				notice,
				versionNumber,
				officialRevision,
				"일반용역",
				"테스트 공고 V" + versionNumber,
				"조달청",
				"수요기관",
				now,
				now.plusSeconds(86400),
				"https://example.test/notice/" + versionNumber,
				"g2b/ref-" + notice.getId() + "-v" + versionNumber,
				"meta-" + versionNumber,
				"snap-" + versionNumber,
				now
		));
	}

	private Checklist saveReadyChecklist(NoticeVersion version, List<SubmissionUnit> units, Instant now) {
		Checklist checklist = Checklist.queued(version, now);
		checklist.markReady(units, now);
		return checklistRepository.saveAndFlush(checklist);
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

	private HttpResponse<String> put(String path, String body, String token) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(body));
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private void cleanup(List<Long> userIds, List<Long> noticeIds) {
		for (Long userId : userIds) {
			redisTemplate.delete("bidpatch:auth:" + userId);
			jdbc.update("""
					delete from submission_marks
					where tracked_notice_id in (select id from tracked_notices where user_id = ?)
					""", userId);
			jdbc.update("delete from tracked_notices where user_id = ?", userId);
		}
		for (Long noticeId : noticeIds) {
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
