package com.bidpatch.server.notice.g2b;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.exception.G2bLookupException;
import com.bidpatch.server.notice.exception.NoticeCollectionException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class G2bAttachmentClientTest {
	private static final String NUMBER = "R26BK01904561";
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-18T00:00:00Z"), ZoneOffset.UTC);

	@Test
	void readsEveryPageOfTheRequestedRevisionInSequenceOrder() {
		List<URI> requests = new ArrayList<>();
		G2bAttachmentClient client = client(uri -> {
			requests.add(uri);
			if (uri.getRawQuery().contains("pageNo=1&")) {
				return page(3, row("000", "3", "기타문서", "서식.hwp", "https://www.g2b.go.kr/f/3"),
						row("000", "1", "공고서", "입찰공고문.pdf", "https://www.g2b.go.kr/f/1"));
			}
			return page(3, row("000", "2", "과업지시서", "과업지시서.hwpx", "https://www.g2b.go.kr/f/2"));
		});

		List<G2bAttachment> attachments = client.list(snapshot(Notice.ProcurementRoute.SERVICE, "000"));

		assertEquals(List.of(
				new G2bAttachment(1, "공고서", "입찰공고문.pdf", "https://www.g2b.go.kr/f/1"),
				new G2bAttachment(2, "과업지시서", "과업지시서.hwpx", "https://www.g2b.go.kr/f/2"),
				new G2bAttachment(3, "기타문서", "서식.hwp", "https://www.g2b.go.kr/f/3")), attachments);
		assertEquals(2, requests.size());
		URI first = requests.getFirst();
		assertEquals("/1230000/ad/BidPublicInfoService02/getBidPblancListInfoAtchFileInfo02", first.getPath());
		assertTrue(first.getRawQuery().startsWith("inqryDiv=2&bidNtceNo=" + NUMBER + "&bidNtceOrd=000&bsnsDivCd=5&"));
		assertTrue(first.getRawQuery().contains("numOfRows=100&type=json&serviceKey=opaque-key"));
		assertTrue(requests.get(1).getRawQuery().contains("pageNo=2&"));
	}

	@Test
	void failsRetryablyWhenThePagesEndBeforeTheTotalCount() {
		List<URI> requests = new ArrayList<>();
		G2bAttachmentClient client = client(uri -> {
			requests.add(uri);
			return page(600, row("000", "1", "공고서", "공고문.pdf", "https://www.g2b.go.kr/f/" + requests.size()));
		});

		NoticeCollectionException error = assertThrows(NoticeCollectionException.class,
				() -> client.list(snapshot(Notice.ProcurementRoute.SERVICE, "000")));

		assertEquals("NOTICE_ATTACHMENT_LIST_UNAVAILABLE", error.code());
		assertTrue(error.retryable());
		assertEquals(5, requests.size());
		assertEquals("INVALID_RESPONSE", assertInstanceOf(G2bLookupException.class, error.getCause()).code());
	}

	@Test
	void keepsOnlyTheRequestedNoticeRevisionAndSafeUniqueLinks() {
		G2bAttachmentClient client = client(uri -> page(7,
				row("001", "1", "공고서", "정정공고문.pdf", "https://www.g2b.go.kr/f/new"),
				row("000", "1", "공고서", "입찰공고문.pdf", "https://www.g2b.go.kr/f/old"),
				row("1", "2", "공고서(변환본)", "정정공고문.hwp", "https://www.g2b.go.kr/f/converted"),
				row("001", "3", "기타문서", "평문.pdf", "http://www.g2b.go.kr/f/insecure"),
				row("001", "4", "기타문서", "키.pdf", "https://www.g2b.go.kr/f?serviceKey=private"),
				row("001", "5", "기타문서", "중복.pdf", "https://www.g2b.go.kr/f/new"),
				"""
				{"bidNtceNo":"R99BK00000001","bidNtceOrd":"001","atchSno":"6","atchFileNm":"다른공고.pdf",
				 "atchFileUrl":"https://www.g2b.go.kr/f/other"}
				"""));

		List<G2bAttachment> attachments = client.list(snapshot(Notice.ProcurementRoute.GOODS, "001"));

		assertEquals(List.of(
				new G2bAttachment(1, "공고서", "정정공고문.pdf", "https://www.g2b.go.kr/f/new"),
				new G2bAttachment(2, "공고서(변환본)", "정정공고문.hwp", "https://www.g2b.go.kr/f/converted")), attachments);
	}

	@Test
	void treatsNoDataAsAnEmptyList() {
		G2bAttachmentClient client = client(uri -> new G2bNoticeClient.ApiResponse(200, """
				{"response":{"header":{"resultCode":"03","resultMsg":"NODATA_ERROR"}}}
				"""));

		assertTrue(client.list(snapshot(Notice.ProcurementRoute.SERVICE, "000")).isEmpty());
		assertTrue(client(uri -> page(0)).list(snapshot(Notice.ProcurementRoute.SERVICE, "000")).isEmpty());
	}

	@Test
	void reportsAuthenticationAndTemporaryFailuresAsRetryableListFailuresWithoutTheKey() {
		G2bAttachmentClient rejected = client(uri -> new G2bNoticeClient.ApiResponse(200, """
				{"OpenAPI_ServiceResponse":{"cmmMsgHeader":{"errMsg":"opaque-key","returnReasonCode":"30"}}}
				"""));
		G2bAttachmentClient unavailable = client(uri -> new G2bNoticeClient.ApiResponse(503, ""));

		NoticeCollectionException authentication = assertThrows(NoticeCollectionException.class,
				() -> rejected.list(snapshot(Notice.ProcurementRoute.SERVICE, "000")));
		NoticeCollectionException temporary = assertThrows(NoticeCollectionException.class,
				() -> unavailable.list(snapshot(Notice.ProcurementRoute.SERVICE, "000")));

		assertEquals("NOTICE_ATTACHMENT_LIST_UNAVAILABLE", authentication.code());
		assertTrue(authentication.retryable());
		assertFalse(authentication.getMessage().contains("opaque-key"));
		assertEquals("AUTHENTICATION_FAILED",
				assertInstanceOf(G2bLookupException.class, authentication.getCause()).code());
		assertEquals("NOTICE_ATTACHMENT_LIST_UNAVAILABLE", temporary.code());
		assertEquals("UPSTREAM_UNAVAILABLE", assertInstanceOf(G2bLookupException.class, temporary.getCause()).code());
	}

	@Test
	void sendsTheBusinessDivisionOfEachProcurementRoute() {
		List<String> queries = new ArrayList<>();
		G2bAttachmentClient client = client(uri -> {
			queries.add(uri.getRawQuery());
			return page(0);
		});

		for (Notice.ProcurementRoute route : List.of(Notice.ProcurementRoute.GOODS, Notice.ProcurementRoute.FOREIGN,
				Notice.ProcurementRoute.WORKS, Notice.ProcurementRoute.SERVICE)) {
			client.list(snapshot(route, "000"));
		}

		assertEquals(List.of("1", "2", "3", "5"), queries.stream()
				.map(query -> query.replaceAll(".*&bsnsDivCd=([0-9]+)&.*", "$1")).toList());
	}

	private static G2bAttachmentClient client(G2bNoticeClient.Transport transport) {
		return new G2bAttachmentClient(new G2bNoticeClient("opaque-key", CLOCK, transport));
	}

	private static G2bNoticeSnapshot snapshot(Notice.ProcurementRoute route, String revision) {
		return new G2bNoticeSnapshot(NUMBER, route, revision, "공고", "등록공고", "기관", "수요기관",
				Instant.parse("2026-12-15T00:00:00Z"), Instant.parse("2026-12-24T08:00:00Z"),
				"https://www.g2b.go.kr/link/notice/", "{}", Notice.Status.ACTIVE);
	}

	private static G2bNoticeClient.ApiResponse page(int totalCount, String... rows) {
		return new G2bNoticeClient.ApiResponse(200, """
				{"response":{"header":{"resultCode":"00","resultMsg":"정상"},"body":{"items":[%s],"totalCount":%d}}}
				""".formatted(String.join(",", rows), totalCount));
	}

	private static String row(String revision, String sequence, String kind, String fileName, String url) {
		return """
				{"bidNtceNo":"%s","bidNtceOrd":"%s","atchSno":"%s","atchDocDivNm":"%s",
				 "atchFileNm":"%s","atchFileUrl":"%s","ntceNticeDt":"2026-12-15 10:00:00"}
				""".formatted(NUMBER, revision, sequence, kind, fileName, url);
	}
}
