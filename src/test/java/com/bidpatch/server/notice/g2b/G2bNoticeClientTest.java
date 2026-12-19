package com.bidpatch.server.notice.g2b;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.exception.G2bLookupException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class G2bNoticeClientTest {
	private static final String NUMBER = "R26BK01503660";
	private static final String SERVICE = "/getBidPblancListInfoServc02";
	private static final String GOODS = "/getBidPblancListInfoThng02";
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-05-24T00:00:00Z"), ZoneOffset.UTC);

	@Test
	void queriesCurrentOfficialServiceAndChoosesTheLatestExactRevision() {
		List<URI> requests = new ArrayList<>();
		G2bNoticeClient client = client("example%2Btest%2Fkey%3D", uri -> {
			requests.add(uri);
			return result(row("002", "2026-05-23 17:00", "정정공고") + "," + row("003", "2026-05-27 17:00:00", "정정공고"), 2);
		});

		G2bNoticeSnapshot notice = client.lookupLatest(NUMBER, "002").orElseThrow();

		assertEquals(Notice.ProcurementRoute.SERVICE, notice.route());
		assertEquals("003", notice.officialRevision());
		assertEquals("무예 백과 데이터베이스 구축 용역", notice.title());
		assertEquals(Instant.parse("2026-05-27T08:00:00Z"), notice.bidDeadlineAt());
		assertEquals(Notice.Status.ACTIVE, notice.status());
		assertEquals("https://www.g2b.go.kr/link/notice/", notice.sourceUrl());
		assertTrue(notice.sourceMetadataJson().contains("ntceSpecDocUrl1"));
		assertTrue(notice.sourceMetadataJson().contains("\"ntceSpecFileNm1\":\"정정공고.pdf\""));
		assertTrue(notice.sourceMetadataJson().contains("\"stdNtceDocUrl\":\"https://www.g2b.go.kr/attachment/1\""));
		assertFalse(notice.sourceMetadataJson().contains("should-not-be-stored"));
		assertEquals(1, requests.size());
		URI uri = requests.getFirst();
		assertEquals("apis.data.go.kr", uri.getHost());
		assertEquals("/1230000/ad/BidPublicInfoService02" + SERVICE, uri.getPath());
		assertTrue(uri.getRawQuery().contains("inqryDiv=2&bidNtceNo=" + NUMBER));
		assertTrue(uri.getRawQuery().contains("serviceKey=example%2Btest%2Fkey%3D"));
	}

	@Test
	void looksBeyondServiceOnlyWhenTheGatewayConfirmsThereIsNoRecord() {
		List<String> paths = new ArrayList<>();
		G2bNoticeClient client = client("opaque-key", uri -> {
			paths.add(uri.getPath());
			if (uri.getPath().endsWith(SERVICE)) {
				return new G2bNoticeClient.ApiResponse(200, """
						{"response":{"header":{"resultCode":"03","resultMsg":"NODATA_ERROR"}}}
						""");
			}
			return result(row("000", "", "일반공고"), 1);
		});

		G2bNoticeSnapshot notice = client.lookupLatest(NUMBER, null).orElseThrow();

		assertEquals(List.of("/1230000/ad/BidPublicInfoService02" + SERVICE,
				"/1230000/ad/BidPublicInfoService02" + GOODS), paths);
		assertEquals(Notice.ProcurementRoute.GOODS, notice.route());
		assertEquals(Notice.Status.UNKNOWN, notice.status());
	}

	@Test
	void distinguishesCancellationAndAStaleGatewayRevision() {
		G2bNoticeClient client = client("opaque-key", uri -> result(row("001", "2026-05-27 17:00:00", "취소공고"), 1));

		assertTrue(client.lookupLatest(NUMBER, "001").orElseThrow().ended());
		G2bLookupException exception = assertThrows(G2bLookupException.class, () -> client.lookupLatest(NUMBER, "002"));
		assertEquals("STALE_REVISION", exception.code());
		assertTrue(exception.retryable());
	}

	@Test
	void reportsAuthenticationFailureWithoutFallingBackOrExposingTheKey() {
		List<URI> requests = new ArrayList<>();
		G2bNoticeClient client = client("opaque-key", uri -> {
			requests.add(uri);
			return new G2bNoticeClient.ApiResponse(200, """
					{"OpenAPI_ServiceResponse":{"cmmMsgHeader":{"errMsg":"opaque-key","returnReasonCode":"30"}}}
					""");
		});

		G2bLookupException exception = assertThrows(G2bLookupException.class, () -> client.lookupLatest(NUMBER, null));

		assertEquals("AUTHENTICATION_FAILED", exception.code());
		assertFalse(exception.retryable());
		assertFalse(exception.getMessage().contains("opaque-key"));
		assertEquals(1, requests.size());
	}

	@Test
	void distinguishesAllRoutesEmptyFromMissingConfigurationAndInvalidResponse() {
		List<URI> requests = new ArrayList<>();
		G2bNoticeClient empty = client("opaque-key", uri -> {
			requests.add(uri);
			return result("", 0);
		});
		G2bNoticeClient unconfigured = client("", uri -> { throw new AssertionError("unexpected request"); });
		G2bNoticeClient malformed = client("opaque-key", uri -> new G2bNoticeClient.ApiResponse(200, "{}"));

		assertTrue(empty.lookupLatest(NUMBER, null).isEmpty());
		assertEquals(4, requests.size());
		assertFalse(unconfigured.isConfigured());
		assertEquals("CONFIGURATION_REQUIRED",
				assertThrows(G2bLookupException.class, () -> unconfigured.lookupLatest(NUMBER, null)).code());
		assertEquals("INVALID_RESPONSE",
				assertThrows(G2bLookupException.class, () -> malformed.lookupLatest(NUMBER, null)).code());
	}

	@Test
	void dropsUnsafeStandardNoticeDocumentUrlAndAcceptsLegacyAttachmentNameFallback() {
		G2bNoticeClient client = client("opaque-key", uri -> result("""
				{
				  "bidNtceNo":"%s","bidNtceOrd":"001","ntceKindNm":"등록공고",
				  "bidNtceNm":"공고명","bidNtceDt":"2026-05-21 10:00:00","bidClseDt":"2026-05-27 17:00:00",
				  "bidNtceDtlUrl":"https://www.g2b.go.kr/link/notice/",
				  "stdNtceDocUrl":"http://www.g2b.go.kr/insecure-doc",
				  "ntceSpecDocFileNm1":"레거시공고.pdf","ntceSpecDocUrl1":"https://www.g2b.go.kr/attachment/1"
				}
				""".formatted(NUMBER), 1));

		G2bNoticeSnapshot notice = client.lookupLatest(NUMBER, null).orElseThrow();

		assertFalse(notice.sourceMetadataJson().contains("stdNtceDocUrl"));
		assertTrue(notice.sourceMetadataJson().contains("\"ntceSpecFileNm1\":\"레거시공고.pdf\""));
	}

	@Test
	void lookupPolicyHidesLaterRevisionsAndJudgesStatusAtItsReferenceTime() {
		G2bNoticeClient.Transport transport = uri -> result(
				row("000", "2026-05-23 17:00", "등록공고") + "," + row("001", "2026-05-27 17:00:00", "변경공고"), 2);
		G2bLookupPolicy replay = new G2bLookupPolicy() {
			@Override
			public Instant statusReferenceTime(Instant now) {
				return Instant.parse("2026-05-22T00:00:00Z");
			}

			@Override
			public boolean isVisible(String noticeNumber, int officialRevision) {
				return !NUMBER.equals(noticeNumber) || officialRevision <= 0;
			}
		};

		G2bNoticeSnapshot replayed = new G2bNoticeClient("opaque-key", CLOCK, transport, replay)
				.lookupLatest(NUMBER, null).orElseThrow();
		G2bNoticeSnapshot real = new G2bNoticeClient("opaque-key", CLOCK, transport, G2bLookupPolicy.NONE)
				.lookupLatest(NUMBER, null).orElseThrow();

		assertEquals("000", replayed.officialRevision());
		assertEquals(Notice.Status.ACTIVE, replayed.status());
		assertEquals("001", real.officialRevision());
		assertEquals(Notice.Status.ACTIVE, real.status());
		G2bNoticeSnapshot endedOriginal = new G2bNoticeClient("opaque-key", CLOCK, transport, new G2bLookupPolicy() {
			@Override
			public boolean isVisible(String noticeNumber, int officialRevision) {
				return officialRevision == 0;
			}
		}).lookupLatest(NUMBER, null).orElseThrow();
		assertEquals(Notice.Status.ENDED, endedOriginal.status());
	}

	private static G2bNoticeClient client(String key, G2bNoticeClient.Transport transport) {
		return new G2bNoticeClient(key, CLOCK, transport);
	}

	private static G2bNoticeClient.ApiResponse result(String rows, int count) {
		return new G2bNoticeClient.ApiResponse(200, """
				{"response":{"header":{"resultCode":"00","resultMsg":"정상"},"body":{"items":[%s],"totalCount":%d}}}
				""".formatted(rows, count));
	}

	private static String row(String revision, String deadline, String kind) {
		return """
				{
				  "bidNtceNo":"%s","bidNtceOrd":"%s","ntceKindNm":"%s",
				  "bidNtceNm":"무예 백과 데이터베이스 구축 용역","ntceInsttNm":"유네스코국제무예센터",
				  "bidNtceDt":"2026-05-21 10:00:00","bidClseDt":"%s",
				  "bidNtceDtlUrl":"https://www.g2b.go.kr/link/notice/","serviceKey":"should-not-be-stored",
				  "stdNtceDocUrl":"https://www.g2b.go.kr/attachment/1",
				  "ntceSpecFileNm1":"정정공고.pdf","ntceSpecDocUrl1":"https://www.g2b.go.kr/attachment/1"
				}
				""".formatted(NUMBER, revision, kind, deadline);
	}
}
