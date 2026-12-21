package com.bidpatch.server.cp9;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.ObjectMapper;

/** One dedicated QA worker, no production dependencies or tables. Only synthetic aliases are allowed. */
public final class Cp9Report {
	private static final String RUN = System.getProperty("cp9.run");
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final List<Map<String, Object>> EVENTS = new ArrayList<>();
	private static final String MODE = Boolean.getBoolean("cp9.live") ? "full-real" : "spring-fixture";

	private Cp9Report() {}

	public static void record(String scenario, String variant, String subject, String version, String revision,
			String input, String reason, Map<String, ?> expected, Map<String, ?> observed) {
		record(scenario, variant, subject, version, revision, input, reason, expected, observed, List.of());
	}

	public static synchronized void record(String scenario, String variant, String subject, String version,
			String revision, String input, String reason, Map<String, ?> expected, Map<String, ?> observed,
			List<String> agentCases) {
		if (RUN == null) return;
		boolean missing = expected.isEmpty() || reason == null || reason.isBlank()
				|| expected.keySet().stream().anyMatch(key -> observed.get(key) == null);
		boolean match = expected.entrySet().stream().allMatch(entry ->
				Objects.equals(JSON.writeValueAsString(entry.getValue()), JSON.writeValueAsString(observed.get(entry.getKey()))));
		String result = missing ? "INCOMPLETE" : match ? "PASS" : "FAIL";
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("schemaVersion", 2);
		event.put("runId", RUN);
		event.put("eventId", "e%03d".formatted(EVENTS.size() + 1));
		event.put("scenarioId", scenario);
		event.put("variant", variant);
		event.put("mode", MODE);
		event.put("subject", subject);
		event.put("version", version);
		event.put("officialRevision", revision);
		event.put("at", OffsetDateTime.now(ZoneOffset.ofHours(9)).toString());
		event.put("input", input);
		event.put("actor", "SPRING");
		event.put("reason", reason);
		event.put("expected", expected);
		event.put("observed", observed);
		event.put("result", result);
		event.put("agentCases", agentCases);
		EVENTS.add(event);
		try {
			Path folder = Path.of("build", "reports", "cp9", RUN);
			if (EVENTS.size() == 1) {
				Files.createDirectories(folder.getParent());
				Files.createDirectory(folder);
			}
			Files.writeString(folder.resolve("decisions.jsonl"), JSON.writeValueAsString(event) + "\n",
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			writeIndex(folder);
		} catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
		if (!result.equals("PASS")) throw new AssertionError(scenario + "/" + variant + " " + result);
	}

	private static void writeIndex(Path folder) throws IOException {
		Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("schemaVersion", 2);
		summary.put("runId", RUN);
		summary.put("mode", MODE);
		summary.put("source", System.getProperty("cp9.source", "unknown"));
		summary.put("noticeSource", "synthetic-000-001");
		summary.put("smtp", "stub");
		summary.put("tests", System.getProperty("cp9.tests", ""));
		summary.put("events", EVENTS.size());
		for (String result : List.of("PASS", "FAIL", "INCOMPLETE")) {
			summary.put(result, EVENTS.stream().filter(row -> row.get("result").equals(result)).count());
		}
		Files.writeString(folder.resolve("summary.json"), JSON.writeValueAsString(summary));
		StringBuilder index = new StringBuilder("# CP9 · " + MODE + " · " + RUN
				+ "\n\n[사건별 기록](decisions.jsonl) · [집계](summary.json)\n\n"
				+ "모든 필수 시험이 통과한 경우에만 COMPLETE 파일이 생성됩니다. 외부 메일 발송은 차단했습니다.\n\n"
				+ "|장면|사례|사유|기대|관측|결과|\n|---|---|---|---|---|---|\n");
		for (Map<String, Object> row : EVENTS) {
			int scene = switch (row.get("scenarioId").toString()) {
				case "S01" -> 1;
				case "S07" -> 3;
				case "S08" -> 4;
				default -> 2;
			};
			index.append("|%d|%s/%s|%s|%s|%s|%s|%n".formatted(scene, row.get("scenarioId"), row.get("variant"),
					row.get("reason"), row.get("expected"), row.get("observed"), row.get("result")));
		}
		Files.writeString(folder.resolve("index.md"), index);
	}
}
