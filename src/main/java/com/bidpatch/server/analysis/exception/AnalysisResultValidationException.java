package com.bidpatch.server.analysis.exception;

/**
 * Thrown when a completed AI analysis result (checklist, revision comparison, or document review) fails the
 * server's validation, so the attempt is recorded as failed instead of being stored.
 */
public class AnalysisResultValidationException extends RuntimeException {

	public AnalysisResultValidationException(String message) {
		super(message);
	}
}
