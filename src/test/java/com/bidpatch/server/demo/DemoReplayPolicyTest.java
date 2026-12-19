package com.bidpatch.server.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DemoReplayPolicyTest {

	private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");

	@Test
	void hidesRevisionsAboveTheCapUntilReleased() {
		DemoReplayPolicy policy = new DemoReplayPolicy("2026-11-10T00:00:00+09:00", " R26BK01799561=000 , R26BK01805529=1,");

		assertEquals(Instant.parse("2026-11-09T15:00:00Z"), policy.statusReferenceTime(NOW));
		assertEquals(Map.of("R26BK01799561", "000", "R26BK01805529", "001"), policy.revisionCaps());
		assertTrue(policy.isVisible("R26BK01799561", 0));
		assertFalse(policy.isVisible("R26BK01799561", 1));
		assertTrue(policy.isVisible("R26BK01805529", 1));
		assertFalse(policy.isVisible("R26BK01805529", 2));
		assertTrue(policy.isVisible("R26BK00000001", 7));

		assertTrue(policy.release("R26BK01799561"));
		assertFalse(policy.release("R26BK01799561"));
		assertTrue(policy.isVisible("R26BK01799561", 1));

		policy.holdAt("R26BK01799561", "000");
		assertFalse(policy.isVisible("R26BK01799561", 1));
	}

	@Test
	void emptySettingsLeaveLookupsUntouched() {
		DemoReplayPolicy policy = new DemoReplayPolicy("", "");

		assertNull(policy.statusReferenceTime());
		assertEquals(NOW, policy.statusReferenceTime(NOW));
		assertTrue(policy.revisionCaps().isEmpty());
		assertTrue(policy.isVisible("R26BK01799561", 3));
	}

	@Test
	void rejectsMalformedSettingsAtStartup() {
		assertThrows(IllegalArgumentException.class, () -> new DemoReplayPolicy("2026-11-10T00:00:00", ""));
		assertThrows(IllegalArgumentException.class, () -> new DemoReplayPolicy("", "R26BK01799561"));
		assertThrows(IllegalArgumentException.class, () -> new DemoReplayPolicy("", "R26BK01799561=abc"));
		assertThrows(IllegalArgumentException.class, () -> new DemoReplayPolicy("", "bad number=000"));

		DemoReplayPolicy policy = new DemoReplayPolicy("", "");
		assertThrows(IllegalArgumentException.class, () -> policy.holdAt("R26BK01799561", "0001"));
		assertThrows(IllegalArgumentException.class, () -> policy.release("../x"));
	}
}
