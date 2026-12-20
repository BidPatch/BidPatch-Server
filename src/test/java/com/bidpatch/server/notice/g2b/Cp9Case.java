package com.bidpatch.server.notice.g2b;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** 실행별 비공개 대조표. 요청과 실제 저장된 문서 연결을 대조하기 위해 DB의 식별자를 사용한다. */
final class Cp9Case {
	private Cp9Case() {}

	static Map<String, String> read(JdbcTemplate db, int sequence, String analysisId, boolean live) {
		// 한 제안서만 쓰는 시험이다. 문서 연결이 여러 개면 queryForObject가 실패해야 한다.
		return db.queryForObject("""
				select a.id, a.idempotency_key, a.review_id, n.from_version_id, n.to_version_id,
				       c.notice_version_id, r.trigger_source, d.document_id
				from analysis_attempts a
				left join notice_changes n on n.id = a.notice_change_id
				left join reviews r on r.id = a.review_id
				left join review_documents d on d.review_id = r.id
				left join checklists c on c.id = coalesce(a.checklist_id, r.checklist_id)
				where a.analysis_id = ? and a.status = 'SUCCEEDED'
				""", (row, index) -> {
			Map<String, String> fields = new LinkedHashMap<>();
			fields.put("caseId", "C%02d".formatted(sequence));
			fields.put("analysisId", analysisId);
			fields.put("springAttemptId", row.getString("id"));
			fields.put("idempotencyKey", row.getString("idempotency_key"));
			fields.put("executionMode", live ? "real" : "stub");
			if (row.getString("review_id") != null) {
				fields.put("type", "DOCUMENT_REVIEW");
				fields.put("reviewId", row.getString("review_id"));
				fields.put("noticeVersionId", row.getString("notice_version_id"));
				fields.put("triggerSource", row.getString("trigger_source"));
				fields.put("documentId", row.getString("document_id"));
			} else if (row.getString("from_version_id") != null) {
				fields.put("type", "REVISION");
				fields.put("fromVersionId", row.getString("from_version_id"));
				fields.put("toVersionId", row.getString("to_version_id"));
			} else {
				fields.put("type", "INITIAL_CHECKLIST");
				fields.put("noticeVersionId", row.getString("notice_version_id"));
			}
			if (fields.containsValue(null)) throw new AssertionError("CP9 분석 대상이 누락되었습니다.");
			return fields;
		}, analysisId);
	}
}
