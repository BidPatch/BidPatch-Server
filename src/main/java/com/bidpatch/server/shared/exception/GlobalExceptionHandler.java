package com.bidpatch.server.shared.exception;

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
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	@ExceptionHandler(UserException.class)
	public ResponseEntity<ProblemDetail> handleUserException(UserException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), exception.getRetryAfter());
	}

	@ExceptionHandler(NoticeImportException.class)
	public ResponseEntity<ProblemDetail> handleNoticeImportException(NoticeImportException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(TrackedNoticeException.class)
	public ResponseEntity<ProblemDetail> handleTrackedNoticeException(TrackedNoticeException exception) {
		return problem(exception.getStatus(), exception.getCode(), exception.getMessage(), null);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ProblemDetail> handleUnreadableRequest() {
		return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력한 내용을 확인해 주세요.", null);
	}

	@ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class})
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
