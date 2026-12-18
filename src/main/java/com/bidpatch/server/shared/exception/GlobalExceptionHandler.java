package com.bidpatch.server.shared.exception;

import com.bidpatch.server.notice.change.service.NoticeChangeException;
import com.bidpatch.server.notice.checklist.service.ChecklistException;
import com.bidpatch.server.notification.service.NotificationException;
import com.bidpatch.server.submission.completion.service.SubmissionStatusException;
import com.bidpatch.server.submission.document.service.DocumentException;
import com.bidpatch.server.submission.review.service.ReviewException;
import com.bidpatch.server.tracking.imports.service.NoticeImportException;
import com.bidpatch.server.tracking.service.TrackedNoticeException;
import com.bidpatch.server.user.service.UserException;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	@ExceptionHandler(UserException.class)
	public ResponseEntity<ProblemDetail> handleUserException(UserException exception) {
		ResponseEntity<ProblemDetail> response = problem(exception.getStatus(), exception.getCode(),
				exception.getMessage(), exception.getRetryAfter());
		if (exception.getRemainingAttempts() != null && response.getBody() != null) {
			response.getBody().setProperty("remainingAttempts", exception.getRemainingAttempts());
		}
		return response;
	}

	@ExceptionHandler(NoticeImportException.class)
	public ResponseEntity<ProblemDetail> handleNoticeImportException(NoticeImportException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(TrackedNoticeException.class)
	public ResponseEntity<ProblemDetail> handleTrackedNoticeException(TrackedNoticeException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(DocumentException.class)
	public ResponseEntity<ProblemDetail> handleDocumentException(DocumentException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(ChecklistException.class)
	public ResponseEntity<ProblemDetail> handleChecklistException(ChecklistException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(NoticeChangeException.class)
	public ResponseEntity<ProblemDetail> handleNoticeChangeException(NoticeChangeException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(ReviewException.class)
	public ResponseEntity<ProblemDetail> handleReviewException(ReviewException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(SubmissionStatusException.class)
	public ResponseEntity<ProblemDetail> handleSubmissionStatusException(SubmissionStatusException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(NotificationException.class)
	public ResponseEntity<ProblemDetail> handleNotificationException(NotificationException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(MaxUploadSizeExceededException.class)
	public ResponseEntity<ProblemDetail> handleMaxUploadSizeExceeded() {
		return problem(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE",
				"파일 용량은 최대 300MB까지 업로드할 수 있습니다.", null);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ProblemDetail> handleUnreadableRequest() {
		return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력한 내용을 확인해 주세요.", null);
	}

	@ExceptionHandler({
			MethodArgumentNotValidException.class,
			HandlerMethodValidationException.class,
			MissingRequestHeaderException.class,
			MissingServletRequestPartException.class,
			MethodArgumentTypeMismatchException.class
	})
	public ResponseEntity<ProblemDetail> handleValidationException() {
		return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력한 내용을 확인해 주세요.", null);
	}

	@ExceptionHandler(DataAccessException.class)
	public ResponseEntity<ProblemDetail> handleDataAccessException() {
		return problem(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "잠시 후 다시 시도해 주세요.", null);
	}

	protected ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail, Long retryAfter) {
		ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
		body.setProperty("code", code);
		body.setProperty("requestId", UUID.randomUUID().toString());
		ResponseEntity.BodyBuilder response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
		if ("AUTH_REQUIRED".equals(code)) {
			response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		}
		if (retryAfter != null) {
			response.header(HttpHeaders.RETRY_AFTER, retryAfter.toString());
		}
		return response.body(body);
	}
}
