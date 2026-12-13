package com.bidpatch.server.submission.review.controller;

import com.bidpatch.server.analysis.repository.ReviewAnalysisStore;
import com.bidpatch.server.submission.review.dto.ReviewDemoResponse;
import com.bidpatch.server.submission.review.service.ReviewDemoResults;
import com.bidpatch.server.submission.review.service.ReviewDemoWorkspace;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("review-demo")
@RequestMapping("/api/v1/demo/reviews")
@CrossOrigin(origins = {"http://localhost:5173", "http://127.0.0.1:5173"})
public class ReviewDemoController {

	private static final Set<String> SCENARIOS = Set.of("example", "unreadable");
	private final ReviewDemoWorkspace workspace;
	private final ReviewAnalysisStore attempts;
	private final ReviewDemoResults results;
	private final Duration reviewTimeout;

	public ReviewDemoController(ReviewDemoWorkspace workspace, ReviewAnalysisStore attempts, ReviewDemoResults results,
			@Value("${bidpatch.review-demo.review-timeout:2m}") Duration reviewTimeout) {
		if (reviewTimeout.isNegative() || reviewTimeout.isZero()) {
			throw new IllegalArgumentException("bidpatch.review-demo.review-timeout must be positive");
		}
		this.workspace = workspace;
		this.attempts = attempts;
		this.results = results;
		this.reviewTimeout = reviewTimeout;
	}

	@GetMapping("/{scenario}")
	public ReviewDemoResponse get(@PathVariable("scenario") String scenario) {
		return results.read(reviewId(scenario));
	}

	@PostMapping("/{scenario}")
	public ResponseEntity<ReviewDemoResponse> start(@PathVariable("scenario") String scenario,
			@RequestParam(name = "retryAttemptId", required = false) Long retryAttemptId) {
		Long reviewId = reviewId(scenario);
		Instant now = Instant.now();
		attempts.enqueue(reviewId, retryAttemptId, now, now.plus(reviewTimeout));
		return ResponseEntity.accepted().body(results.read(reviewId));
	}

	private Long reviewId(String scenario) {
		if (!SCENARIOS.contains(scenario)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "검토 예제를 찾을 수 없습니다.");
		}
		Long id = workspace.findReviewId(scenario);
		if (id == null) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "검토 예제를 준비하고 있습니다.");
		}
		return id;
	}
}
