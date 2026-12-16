package com.bidpatch.server.notice.g2b;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.CollectedAttachment;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.CollectedOriginals;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.Download;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NoticeOriginalCollectorTest {
	private static final String BODY = "https://www.g2b.go.kr/download/notice";
	private static final String RFP = "https://www.g2b.go.kr/download/requirements";
	private static final String PORTAL = "https://www.g2b.go.kr/link/PNPE027_01/single/";
	private static final byte[] PDF = bytes("%PDF-1.6\nmocked body bytes\n%%EOF");

	@TempDir
	Path directory;

	@Test
	void storesTheNamedBodyAndEachAdditionalAttachmentUsingStableKeys() throws IOException {
		byte[] word = archive("word/document.xml");
		List<URI> downloads = new ArrayList<>();
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) -> {
			downloads.add(source);
			assertTrue(limit > 0);
			return URI.create(BODY).equals(source) ? ok(PDF) : ok(word);
		});
		CollectedOriginals first = collector.collect(snapshot("003", PORTAL, """
				{"ntceSpecDocUrl1":"%s","ntceSpecFileNm1":"제안요청서.docx",
				 "ntceSpecDocUrl2":"%s","ntceSpecFileNm2":"입찰 정정공고문.pdf"}
				""".formatted(RFP, BODY)));
		assertEquals(List.of(URI.create(BODY), URI.create(RFP)), downloads);
		assertTrue(first.documentRef().endsWith(".pdf"));
		assertArrayEquals(PDF, Files.readAllBytes(directory.resolve(first.documentRef())));
		CollectedAttachment attachment = first.attachments().getFirst();
		assertEquals("제안요청서.docx", attachment.fileName());
		assertEquals(RFP, attachment.sourceUrl());
		assertTrue(attachment.storageKey().endsWith(".docx"));
		assertArrayEquals(word, Files.readAllBytes(directory.resolve(attachment.storageKey())));
		assertEquals(2, first.attachments().size());
		assertEquals(first.documentRef(), first.attachments().get(1).storageKey());
		assertEquals(64, first.sourceMetadataHash().length());
	}

	@Test
	void hashesActualContentAndMeaningfulFieldsWithoutDependingOnLinkOrder() {
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) ->
				ok(source.getPath().equals("/download/notice") ? PDF : bytes("%PDF-1.6\nrequirements\n%%EOF")));
		String original = """
				{"ntceSpecDocUrl1":"%s","ntceSpecFileNm1":"입찰공고문.pdf",
				 "ntceSpecDocUrl2":"%s","ntceSpecFileNm2":"설명자료.pdf","chgDt":"today","opengDt":"202606011000"}
				""".formatted(BODY, RFP);
		String reordered = """
				{"ntceSpecDocUrl2":"%s?v=2","ntceSpecFileNm2":"입찰공고문.pdf",
				 "ntceSpecDocUrl1":"%s?v=2","ntceSpecFileNm1":"설명자료.pdf","chgDt":"tomorrow","opengDt":"202606011000"}
				""".formatted(BODY, RFP);
		CollectedOriginals first = collector.collect(snapshot("003", PORTAL, original));
		CollectedOriginals next = collector.collect(snapshot("003", PORTAL, reordered));
		assertEquals(first.documentRef(), next.documentRef());
		assertEquals(first.snapshotHash(), next.snapshotHash());
		assertNotEquals(first.sourceMetadataHash(), next.sourceMetadataHash());
		assertNotEquals(first.snapshotHash(),
				collector.collect(snapshot("003", PORTAL, original.replace("202606011000", "202606021000"))).snapshotHash());
	}

	@Test
	void prefersACorrectionNoticeOverTheBaseNoticeAndKeepsBothPublicFiles() throws IOException {
		byte[] earlier = bytes("%PDF-1.6\nbase notice\n%%EOF");
		List<URI> downloads = new ArrayList<>();
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) -> {
			downloads.add(source);
			return ok(URI.create(BODY).equals(source) ? PDF : earlier);
		});
		CollectedOriginals result = collector.collect(snapshot("003", PORTAL, """
				{"ntceSpecDocUrl1":"%s","ntceSpecFileNm1":"용역 입찰공고.pdf",
				 "ntceSpecDocUrl2":"%s","ntceSpecFileNm2":"용역 입찰 재정정공고.pdf"}
				""".formatted(RFP, BODY)));
		assertEquals(List.of(URI.create(BODY), URI.create(RFP)), downloads);
		assertArrayEquals(PDF, Files.readAllBytes(directory.resolve(result.documentRef())));
		assertArrayEquals(earlier, Files.readAllBytes(directory.resolve(result.attachments().getFirst().storageKey())));
		assertEquals(result.documentRef(), result.attachments().get(1).storageKey());
	}

	@Test
	void acceptsADirectOriginalAndRetainsHwpArchiveSuffix() throws IOException {
		byte[] hwpx = archive("Contents/content.hpf");
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) ->
				new Download(200, "application/hwpx", hwpx));
		CollectedOriginals result = collector.collect(snapshot("003", BODY, "{}"));
		assertTrue(result.documentRef().endsWith(".hwpx"));
		assertArrayEquals(hwpx, Files.readAllBytes(directory.resolve(result.documentRef())));
		assertTrue(result.attachments().isEmpty());
	}

	@Test
	void rejectsPortalHtmlAndJsonInsteadOfCommittingANoticeBody() {
		for (String invalid : List.of("<html><script src='portal.js'></script></html>", "{\"status\":\"ok\"}")) {
			NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) -> ok(bytes(invalid)));
			NoticeCollectionException error = assertThrows(NoticeCollectionException.class,
					() -> collector.collect(snapshot("003", PORTAL, "{}")));
			assertEquals("NOTICE_ORIGINAL_NOT_PROVIDED", error.code());
			assertFalse(error.retryable());
			assertFalse(Files.exists(directory.resolve("g2b-public/originals")));
		}
	}

	@Test
	void rejectsUnapprovedAttachmentHostsBeforeDownloading() {
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) -> {
			throw new AssertionError("an invalid source cannot be requested");
		});
		for (String invalid : List.of("https://www.g2b.go.kr.example.org/file", "http://www.g2b.go.kr/file",
				"https://name@www.g2b.go.kr/file", "https://www.g2b.go.kr/file?serviceKey=private")) {
			NoticeCollectionException error = assertThrows(NoticeCollectionException.class,
					() -> collector.collect(snapshot("003", BODY, """
							{"ntceSpecDocUrl1":"%s","ntceSpecDocFileNm1":"공고문.pdf"}
							""".formatted(invalid))));
			assertEquals("NOTICE_ORIGINAL_SOURCE_INVALID", error.code());
		}
	}

	@Test
	void rejectsRedirectsAndMarksOnlyTransientDownloadFailuresRetryable() {
		NoticeCollectionException redirect = assertThrows(NoticeCollectionException.class,
				() -> new NoticeOriginalCollector(directory, (source, limit) -> new Download(302, "", new byte[0]))
						.collect(snapshot("003", BODY, "{}")));
		assertEquals("NOTICE_ORIGINAL_UNAVAILABLE", redirect.code());
		assertFalse(redirect.retryable());

		NoticeCollectionException unavailable = assertThrows(NoticeCollectionException.class,
				() -> new NoticeOriginalCollector(directory, (source, limit) -> new Download(503, "", new byte[0]))
						.collect(snapshot("003", BODY, "{}")));
		assertEquals("NOTICE_ORIGINAL_TEMPORARILY_UNAVAILABLE", unavailable.code());
		assertTrue(unavailable.retryable());
	}

	@Test
	void fallsBackToStandardNoticeDocUrlAndDecodesContentDispositionFileNames() throws IOException {
		byte[] hwpx = archive("Contents/content.hpf");
		List<URI> downloads = new ArrayList<>();
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) -> {
			downloads.add(source);
			if (URI.create(BODY).equals(source)) {
				return new Download(200, "application/octet-stream", hwpx,
						"attachment;filename=%EA%B3%B5%EA%B3%A0%EB%AC%B8%282027%29.hwpx;");
			}
			return new Download(200, "application/pdf", PDF,
					"attachment; filename*=UTF-8''%EC%82%AC%EC%97%85%EC%95%88%EB%82%B4.pdf");
		});
		CollectedOriginals result = collector.collect(snapshot("000", PORTAL, """
				{"stdNtceDocUrl":"%s",
				 "ntceSpecDocUrl1":"%s",
				 "ntceSpecDocUrl2":"%s"}
				""".formatted(BODY, BODY, RFP)));

		assertEquals(List.of(URI.create(BODY), URI.create(RFP)), downloads);
		assertTrue(result.documentRef().endsWith(".hwpx"));
		assertEquals(2, result.attachments().size());
		assertEquals("공고문(2027).hwpx", result.attachments().get(0).fileName());
		assertEquals(result.documentRef(), result.attachments().get(0).storageKey());
		assertEquals("사업안내.pdf", result.attachments().get(1).fileName());
		assertTrue(result.attachments().get(1).storageKey().endsWith(".pdf"));
	}

	@Test
	void acceptsLegacyNtceSpecDocFileNmMetadataForBackwardCompatibility() {
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) -> ok(PDF));
		CollectedOriginals result = collector.collect(snapshot("000", PORTAL, """
				{"ntceSpecDocUrl1":"%s","ntceSpecDocFileNm1":"입찰공고문.pdf"}
				""".formatted(BODY)));

		assertTrue(result.documentRef().endsWith(".pdf"));
		assertEquals("입찰공고문.pdf", result.attachments().getFirst().fileName());
	}

	@Test
	void storesLegacyOleHwpAttachmentsUploadedWithHwpxExtensionAsHwp() throws IOException {
		byte[] legacyHwp = new byte[] {
				(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1,
				0x00, 0x00, 0x00, 0x00
		};
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) ->
				URI.create(BODY).equals(source) ? ok(PDF) : ok(legacyHwp));
		CollectedOriginals result = collector.collect(snapshot("000", PORTAL, """
				{"ntceSpecDocUrl1":"%s","ntceSpecFileNm1":"공고문.pdf",
				 "ntceSpecDocUrl2":"%s","ntceSpecFileNm2":"제안요청서.hwpx"}
				""".formatted(BODY, RFP)));

		assertEquals(2, result.attachments().size());
		CollectedAttachment rfp = result.attachments().get(1);
		assertEquals("제안요청서.hwpx", rfp.fileName());
		assertTrue(rfp.storageKey().endsWith(".hwp"));
		assertArrayEquals(legacyHwp, Files.readAllBytes(directory.resolve(rfp.storageKey())));

		NoticeCollectionException unknownOle = assertThrows(NoticeCollectionException.class,
				() -> collector.collect(snapshot("000", PORTAL, """
						{"ntceSpecDocUrl1":"%s","ntceSpecFileNm1":"공고문.pdf",
						 "ntceSpecDocUrl2":"%s","ntceSpecFileNm2":"unknown.bin"}
						""".formatted(BODY, RFP))));
		assertEquals("NOTICE_ATTACHMENT_INVALID", unknownOle.code());
	}

	@Test
	void rejectsAnArchiveThatIsNotTheOfficeDocumentNamedByApi() throws IOException {
		byte[] nonWord = archive("random.txt");
		NoticeOriginalCollector collector = new NoticeOriginalCollector(directory, (source, limit) -> ok(nonWord));
		NoticeCollectionException error = assertThrows(NoticeCollectionException.class,
				() -> collector.collect(snapshot("003", PORTAL, """
						{"ntceSpecDocUrl1":"%s","ntceSpecFileNm1":"정정공고문.docx"}
						""".formatted(BODY))));
		assertEquals("NOTICE_ORIGINAL_ARCHIVE_INVALID", error.code());
		assertFalse(error.retryable());
	}

	private static G2bNoticeSnapshot snapshot(String revision, String sourceUrl, String metadata) {
		return new G2bNoticeSnapshot("R26BK01503660", Notice.ProcurementRoute.SERVICE, revision,
				"입찰 공고", "정정공고", "기관", "수요기관", Instant.parse("2026-05-25T00:00:00Z"),
				Instant.parse("2026-06-01T00:00:00Z"), sourceUrl, metadata, Notice.Status.ACTIVE);
	}

	private static Download ok(byte[] bytes) {
		return new Download(200, "application/octet-stream", bytes);
	}

	private static byte[] archive(String entry) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry(entry));
			zip.write(bytes("<fixture/>"));
			zip.closeEntry();
		}
		return bytes.toByteArray();
	}

	private static byte[] bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}
}
