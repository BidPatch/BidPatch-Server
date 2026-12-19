package com.bidpatch.server.notice.g2b;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration(proxyBeanMethods = false)
class Cp9Procurement {
	static final String NUMBER = "R99BK00000009";
	private static final String BASE = "https://www.g2b.go.kr/cp9/";
	private final String deadline = LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(10)
			.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
	final AtomicInteger lookups = new AtomicInteger();
	final AtomicInteger downloads = new AtomicInteger();
	private volatile String revision = "000";
	volatile boolean outage;

	void advance() {
		if (!revision.equals("000")) throw new IllegalStateException("이미 정정된 공고입니다.");
		revision = "001";
	}

	static byte[] pdf(String label) {
		try (InputStream stream = Cp9Procurement.class.getResourceAsStream("/cp9/" + label + ".pdf")) {
			return Objects.requireNonNull(stream).readAllBytes();
		} catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}

	@Bean
	@Primary
	G2bNoticeClient cp9Client() {
		return new G2bNoticeClient("cp9-only", Clock.systemUTC(), this::response);
	}

	@Bean
	@Primary
	NoticeOriginalCollector cp9Collector(@Value("${BIDPATCH_STORAGE_ROOT}") String root,
			G2bAttachmentClient attachments) {
		return new NoticeOriginalCollector(Path.of(root), attachments::list, (source, limit) -> {
			if (!source.toString().equals(BASE + revision + ".pdf")) throw new AssertionError("허용되지 않은 다운로드");
			byte[] bytes = pdf(revision);
			if (bytes.length > limit) throw new AssertionError("파일 크기 초과");
			downloads.incrementAndGet();
			return new NoticeOriginalCollector.Download(200, "application/pdf", bytes);
		});
	}

	private G2bNoticeClient.ApiResponse response(URI uri) {
		if (outage) return new G2bNoticeClient.ApiResponse(503, "{}");
		String query = uri.getQuery();
		if (!query.contains("bidNtceNo=" + NUMBER + "&") || !query.contains("pageNo=1&")) {
			throw new AssertionError("예상하지 않은 조회");
		}
		String row;
		if (uri.getPath().endsWith("/" + G2bAttachmentClient.OPERATION)
				&& query.contains("bidNtceOrd=" + revision + "&") && query.contains("bsnsDivCd=5&")) {
			row = """
					{"bidNtceNo":"%s","bidNtceOrd":"%s","atchSno":"1","atchDocDivNm":"공고서",
					"atchFileNm":"공고문.pdf","atchFileUrl":"%s"}
					""".formatted(NUMBER, revision, BASE + revision + ".pdf");
		} else if (uri.getPath().endsWith("/getBidPblancListInfoServc02")) {
			lookups.incrementAndGet();
			row = """
					{"bidNtceNo":"%s","bidNtceOrd":"%s","bidNtceNm":"가상 공고 · 웹 접근성 개선",
					"ntceKindNm":"%s","ntceInsttNm":"가상 기관","bidClseDt":"%s",
					"ntceSpecFileNm1":"공고문.pdf","ntceSpecDocUrl1":"%s"}
					""".formatted(NUMBER, revision, revision.equals("000") ? "등록공고" : "정정공고",
					deadline, BASE + revision + ".pdf");
		} else {
			throw new AssertionError("허용되지 않은 조회");
		}
		return new G2bNoticeClient.ApiResponse(200, """
				{"response":{"header":{"resultCode":"00"},"body":{"totalCount":1,"items":[%s]}}}
				""".formatted(row));
	}
}
