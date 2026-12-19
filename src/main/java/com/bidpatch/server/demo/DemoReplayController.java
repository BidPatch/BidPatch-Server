package com.bidpatch.server.demo;

import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService;
import com.bidpatch.server.notice.change.service.NoticeRevisionMonitorService.CheckOutcome;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import com.bidpatch.server.user.dto.UserSummary;
import com.bidpatch.server.user.security.User;
import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Controls the replay of a past notice while recording a demo. Exists only under the {@code demo} profile.
 * Releasing a cap and then asking for a revision check makes the real next revision appear as a correction.
 */
@RestController
@RequiredArgsConstructor
@Profile("demo")
@RequestMapping("/api/v1/demo/replay")
public class DemoReplayController {

	private final DemoReplayPolicy policy;
	private final NoticeRepository noticeRepository;
	private final TrackedNoticeRepository trackedNoticeRepository;
	private final NoticeRevisionMonitorService noticeRevisionMonitorService;

	@GetMapping
	public ResponseEntity<ReplayState> getState(@User UserSummary user) {
		return noStore(state());
	}

	@PutMapping("/notices/{noticeNumber}/revision-cap")
	public ResponseEntity<ReplayState> holdAt(
			@User UserSummary user,
			@PathVariable String noticeNumber,
			@RequestBody RevisionCapRequest request
	) {
		validated(() -> {
			policy.holdAt(noticeNumber, request == null ? null : request.revision());
			return null;
		});
		return noStore(state());
	}

	@DeleteMapping("/notices/{noticeNumber}/revision-cap")
	public ResponseEntity<ReplayState> release(@User UserSummary user, @PathVariable String noticeNumber) {
		validated(() -> policy.release(noticeNumber));
		return noStore(state());
	}

	/** Runs the hourly revision check now for one notice the user tracks. */
	@PostMapping("/notices/{noticeNumber}/revision-check")
	public ResponseEntity<RevisionCheckResponse> checkNow(@User UserSummary user, @PathVariable String noticeNumber) {
		validated(() -> DemoReplayPolicy.requireNumber(noticeNumber));
		Notice notice = noticeRepository.findByNoticeNumber(noticeNumber)
				.filter(found -> trackedNoticeRepository.findByUserIdAndNoticeId(user.userId(), found.getId())
						.filter(tracked -> tracked.getUntrackedAt() == null)
						.isPresent())
				.orElseThrow(() -> new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND, "추적 중인 공고가 아닙니다."));
		CheckOutcome outcome = noticeRevisionMonitorService.checkNotice(notice.getId());
		return noStore(new RevisionCheckResponse(noticeNumber, outcome));
	}

	private ReplayState state() {
		return new ReplayState(policy.statusReferenceTime(), policy.revisionCaps());
	}

	private static <T> T validated(Supplier<T> action) {
		try {
			return action.get();
		} catch (IllegalArgumentException exception) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, exception.getMessage());
		}
	}

	private static <T> ResponseEntity<T> noStore(T body) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
	}

	public record RevisionCapRequest(String revision) {
	}

	public record ReplayState(Instant statusReferenceTime, Map<String, String> revisionCaps) {
	}

	public record RevisionCheckResponse(String noticeNumber, CheckOutcome outcome) {
	}
}
