package com.bidpatch.server.notice.g2b;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Only replaces HTTP. IDs, attempts, inputs and follow-up decisions belong to Spring. */
final class Cp9AgentStub implements AutoCloseable {
	private static final String PATH = "/internal/v1/analyses";
	private static final List<String> ORDER = List.of("INITIAL_CHECKLIST", "DOCUMENT_REVIEW",
			"REVISION", "DOCUMENT_REVIEW", "DOCUMENT_REVIEW");
	private final HttpServer server;
	private final JdbcTemplate db;
	private final ObjectMapper mapper = new ObjectMapper();
	private final Map<String, Object> responses = new HashMap<>();
	private final String token;
	private volatile Throwable failed;

	Cp9AgentStub(int port, String token, JdbcTemplate db) throws IOException {
		this.db = db;
		this.token = token;
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
		server.createContext(PATH, this::exchange);
		server.start();
	}

	void verify() {
		if (failed != null) throw new AssertionError("Agent 요청이 예상과 다릅니다.", failed);
	}

	private void exchange(HttpExchange request) throws IOException {
		try (request) {
			Object response;
			int code;
			try {
				check(("Bearer " + token).equals(request.getRequestHeaders().getFirst("Authorization")));
				String path = request.getRequestURI().getPath();
				if ("POST".equals(request.getRequestMethod()) && PATH.equals(path)) {
					int index = responses.size();
					JsonNode body = mapper.readTree(request.getRequestBody().readAllBytes());
					String type = ORDER.get(index);
					String key = request.getRequestHeaders().getFirst("Idempotency-Key");
					check(body.path("type").asString().equals(type));
					check(key != null && key.equals(db.queryForObject(
							"select idempotency_key from analysis_attempts order by id desc limit 1", String.class)));
					String id = "ana_cp9_" + index;
					responses.put(PATH + "/" + id, Map.of("analysisId", id, "type", type, "status", "SUCCEEDED",
							"result", result(index, body)));
					response = Map.of("analysisId", id, "status", "QUEUED");
					code = 202;
				} else {
					check("GET".equals(request.getRequestMethod()) && responses.containsKey(path));
					response = responses.get(path);
					code = 200;
				}
			} catch (RuntimeException | AssertionError error) {
				failed = error;
				response = Map.of();
				code = 400;
			}
			byte[] data = mapper.writeValueAsString(response).getBytes(StandardCharsets.UTF_8);
			request.getResponseHeaders().set("Content-Type", "application/json");
			request.sendResponseHeaders(code, data.length);
			request.getResponseBody().write(data);
		}
	}

	private static void check(boolean ok) {
		if (!ok) throw new AssertionError("Unexpected fixture request");
	}

	private String latest(String table) {
		return db.queryForObject("select max(id) from " + table, Long.class).toString();
	}

	private List<?> evidence(String version, boolean revised) {
		return List.of(Map.of("noticeVersionId", version, "location", "1쪽", "excerpt",
				"하자보수 기간 내에 " + (revised ? "무상으로 " : "") + "시정하는 계획"));
	}

	private Object result(int index, JsonNode body) {
		boolean revised = index >= 2;
		String version = latest("notice_versions");
		List<?> evidence = evidence(version, revised);
		if (index == 1 || index == 3 || index == 4) {
			String review = latest("reviews");
			check(review.equals(body.path("reviewId").asString()));
			String document = db.queryForObject("select document_id from review_documents where review_id=?",
					Long.class, review).toString();
			boolean missing = index == 3;
			return Map.of("reviewId", review, "items", List.of(Map.of(
					"checklistItemId", latest("checklist_items"), "status", missing ? "NEEDS_UPDATE" : "SATISFIED",
					"reason", missing ? "비용 조건이 없습니다." : "시정 조건을 충족합니다.",
					"nextAction", missing ? "5.1항에 무상 시정을 명시하세요." : "",
					"noticeEvidence", evidence, "documentEvidence", List.of(Map.of("documentId", document,
							"location", "1쪽", "excerpt", index == 4 ? "무상으로 시정합니다." : "시정합니다.")))));
		}
		Map<String, Object> result = new HashMap<>();
		Map<String, Object> item = new HashMap<>(Map.of("position", 1, "title", "웹 접근성 시정",
				"applicability", "공통", "requiredDocuments", List.of("기술제안서"), "submissionMethod", "제안서",
				"criteria", revised ? "5.1항 무상 시정" : "5.1항 시정", "evidence", evidence));
		if (revised) {
			String before = db.queryForObject("select min(id) from notice_versions", Long.class).toString();
			check(before.equals(body.path("fromVersionId").asString()) && version.equals(body.path("toVersionId").asString()));
			String previous = latest("checklist_items");
			item.put("previousItemId", previous);
			result.put("fromVersionId", before);
			result.put("toVersionId", version);
			result.put("changes", List.of(Map.of("category", "REQUIREMENT", "kind", "UPDATED",
					"summary", "무상 조건 추가", "beforeEvidence", evidence(before, false), "afterEvidence", evidence,
					"previousItemIds", List.of(previous), "newItemPositions", List.of(1))));
		} else {
			check(version.equals(body.path("noticeVersionId").asString()));
			result.put("noticeVersionId", version);
		}
		result.put("checklistItems", List.of(item));
		result.put("submissionUnits", List.of(Map.of("unitCode", "PROPOSAL", "label", "기술제안서", "evidence", evidence)));
		return result;
	}

	@Override public void close() {
		server.stop(0);
	}
}
