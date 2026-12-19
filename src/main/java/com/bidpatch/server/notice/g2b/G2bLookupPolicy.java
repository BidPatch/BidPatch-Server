package com.bidpatch.server.notice.g2b;

import java.time.Instant;

/**
 * Adjusts how {@link G2bNoticeClient} reads public notices. Production uses {@link #NONE}; the {@code demo}
 * profile replaces it so that a past notice can be replayed from its original revision.
 */
public interface G2bLookupPolicy {

	/** Reads every revision and judges the bid status against the real time. */
	G2bLookupPolicy NONE = new G2bLookupPolicy() {
	};

	/** The time a bid deadline is compared with to decide whether the notice is still open. */
	default Instant statusReferenceTime(Instant now) {
		return now;
	}

	/** Whether the given official revision may be seen. Hidden revisions are treated as not yet published. */
	default boolean isVisible(String noticeNumber, int officialRevision) {
		return true;
	}
}
