package com.bidpatch.server.notice.g2b;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.exception.G2bLookupException;
import com.bidpatch.server.notice.exception.NoticeCollectionException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Lists a notice revision's attachments from the G2B attachment-only OpenAPI.
 * Unlike the ten {@code ntceSpecDocUrl} fields of the general lookup, it returns every attachment
 * with its document kind ({@code 공고서}, {@code 과업지시서}, ...).
 */
@Component
public class G2bAttachmentClient {
	static final String OPERATION = "getBidPblancListInfoAtchFileInfo02";
	static final String UNAVAILABLE_CODE = "NOTICE_ATTACHMENT_LIST_UNAVAILABLE";

	private static final Logger log = LoggerFactory.getLogger(G2bAttachmentClient.class);

	private final G2bNoticeClient noticeClient;

	public G2bAttachmentClient(G2bNoticeClient noticeClient) {
		this.noticeClient = noticeClient;
	}

	/**
	 * Returns the attachments of exactly {@code snapshot}'s official revision, ordered by {@code atchSno}
	 * with duplicate URLs merged. An empty list means G2B has no attachment rows for the revision.
	 *
	 * @throws NoticeCollectionException {@value #UNAVAILABLE_CODE} (retryable) when the list cannot be read
	 *                                   completely, so that a partial list is never stored as a version
	 */
	public List<G2bAttachment> list(G2bNoticeSnapshot snapshot) {
		try {
			int requested = G2bNoticeClient.revision(snapshot.officialRevision());
			String query = "bidNtceNo=" + G2bNoticeClient.encode(snapshot.noticeNumber())
					+ "&bidNtceOrd=" + G2bNoticeClient.encode(snapshot.officialRevision())
					+ "&bsnsDivCd=" + businessDivisionCode(snapshot.route());
			List<G2bAttachment> matched = new ArrayList<>();
			for (JsonNode row : noticeClient.readAllRows(OPERATION, query)) {
				G2bAttachment attachment = attachment(row, snapshot.noticeNumber(), requested);
				if (attachment != null) {
					matched.add(attachment);
				}
			}
			matched.sort(Comparator.comparing(G2bAttachment::sequence, Comparator.nullsLast(Comparator.naturalOrder())));
			Map<String, G2bAttachment> byUrl = new LinkedHashMap<>();
			for (G2bAttachment attachment : matched) {
				byUrl.putIfAbsent(attachment.sourceUrl(), attachment);
			}
			return List.copyOf(byUrl.values());
		} catch (G2bLookupException exception) {
			log.warn("조달청 첨부 목록 조회에 실패했습니다 (noticeNumber={}, revision={}, code={})",
					snapshot.noticeNumber(), snapshot.officialRevision(), exception.code());
			throw new NoticeCollectionException(UNAVAILABLE_CODE, "조달청에서 공고 첨부 목록을 확인하지 못했습니다.",
					true, exception);
		}
	}

	static String businessDivisionCode(Notice.ProcurementRoute route) {
		return switch (route) {
			case GOODS -> "1";
			case FOREIGN -> "2";
			case WORKS -> "3";
			case SERVICE -> "5";
		};
	}

	private static G2bAttachment attachment(JsonNode row, String noticeNumber, int requestedRevision) {
		if (!row.isObject() || G2bNoticeClient.text(row, "bidNtceNo") == null) {
			throw new G2bLookupException(G2bLookupException.Reason.INVALID_RESPONSE);
		}
		if (!noticeNumber.equals(G2bNoticeClient.text(row, "bidNtceNo"))
				|| G2bNoticeClient.revision(G2bNoticeClient.text(row, "bidNtceOrd")) != requestedRevision) {
			return null;
		}
		String url = G2bNoticeClient.safeSource(G2bNoticeClient.text(row, "atchFileUrl"));
		if (url == null) {
			log.warn("허용되지 않은 첨부 링크를 제외했습니다 (noticeNumber={}, atchSno={})",
					noticeNumber, G2bNoticeClient.text(row, "atchSno"));
			return null;
		}
		return new G2bAttachment(sequence(G2bNoticeClient.text(row, "atchSno")),
				G2bNoticeClient.text(row, "atchDocDivNm"), G2bNoticeClient.text(row, "atchFileNm"), url);
	}

	private static Integer sequence(String value) {
		if (value == null || !value.matches("[0-9]{1,9}")) {
			return null;
		}
		return Integer.valueOf(value);
	}
}
