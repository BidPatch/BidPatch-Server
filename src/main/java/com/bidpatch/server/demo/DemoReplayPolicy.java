package com.bidpatch.server.demo;

import com.bidpatch.server.notice.g2b.G2bLookupPolicy;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Replays a past G2B notice for a demo. The bid status is judged at a fixed reference time instead of now, and a
 * revision cap keeps later official revisions hidden until it is released, so that releasing the cap lets the
 * revision monitor detect a real correction. Only the G2B status judgment uses the reference time: reminders,
 * mail, analysis expiry and sessions keep the real clock.
 */
@Component
@Profile("demo")
public class DemoReplayPolicy implements G2bLookupPolicy {

	static final Pattern NOTICE_NUMBER = Pattern.compile("[A-Za-z0-9-]{1,64}");
	static final Pattern REVISION = Pattern.compile("[0-9]{1,3}");

	private final Instant statusReferenceTime;
	private final Map<String, Integer> revisionCaps = new ConcurrentHashMap<>();

	public DemoReplayPolicy(
			@Value("${bidpatch.demo.status-reference-time:}") String statusReferenceTime,
			@Value("${bidpatch.demo.revision-caps:}") String revisionCaps
	) {
		this.statusReferenceTime = parseTime(statusReferenceTime);
		parseCaps(revisionCaps).forEach(this.revisionCaps::put);
	}

	@Override
	public Instant statusReferenceTime(Instant now) {
		return statusReferenceTime == null ? now : statusReferenceTime;
	}

	@Override
	public boolean isVisible(String noticeNumber, int officialRevision) {
		Integer cap = revisionCaps.get(noticeNumber);
		return cap == null || officialRevision <= cap;
	}

	public Instant statusReferenceTime() {
		return statusReferenceTime;
	}

	/** Current caps as three-digit revisions, ordered by notice number. */
	public Map<String, String> revisionCaps() {
		Map<String, String> caps = new TreeMap<>();
		revisionCaps.forEach((number, revision) -> caps.put(number, format(revision)));
		return caps;
	}

	public void holdAt(String noticeNumber, String revision) {
		revisionCaps.put(requireNumber(noticeNumber), parseRevision(revision));
	}

	/** Makes every revision of the notice visible again. Returns whether a cap was removed. */
	public boolean release(String noticeNumber) {
		return revisionCaps.remove(requireNumber(noticeNumber)) != null;
	}

	static Map<String, Integer> parseCaps(String value) {
		Map<String, Integer> caps = new TreeMap<>();
		if (value == null || value.isBlank()) {
			return caps;
		}
		for (String entry : value.split(",")) {
			if (entry.isBlank()) {
				continue;
			}
			String[] parts = entry.split("=", -1);
			if (parts.length != 2) {
				throw new IllegalArgumentException("bidpatch.demo.revision-caps 항목은 공고번호=차수 형식이어야 합니다: " + entry.strip());
			}
			caps.put(requireNumber(parts[0].strip()), parseRevision(parts[1].strip()));
		}
		return caps;
	}

	static Instant parseTime(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return OffsetDateTime.parse(value.strip()).toInstant();
		} catch (DateTimeParseException exception) {
			throw new IllegalArgumentException(
					"bidpatch.demo.status-reference-time은 시간대가 있는 ISO-8601 시각이어야 합니다 (예: 2026-11-10T00:00:00+09:00)",
					exception);
		}
	}

	static String requireNumber(String noticeNumber) {
		if (noticeNumber == null || !NOTICE_NUMBER.matcher(noticeNumber).matches()) {
			throw new IllegalArgumentException("공고번호 형식이 올바르지 않습니다.");
		}
		return noticeNumber;
	}

	static int parseRevision(String revision) {
		if (revision == null || !REVISION.matcher(revision).matches()) {
			throw new IllegalArgumentException("차수는 숫자 1~3자리여야 합니다 (예: 000).");
		}
		return Integer.parseInt(revision);
	}

	private static String format(int revision) {
		return String.format("%03d", revision);
	}
}
