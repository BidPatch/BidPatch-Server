package com.bidpatch.server.shared.exception;

import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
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

	@ExceptionHandler(ApplicationException.class)
	public ResponseEntity<ProblemDetail> handleApplicationException(ApplicationException exception) {
		ResponseEntity<ProblemDetail> response = problem(exception.getErrorCode(), exception.getMessage(),
				exception.getRetryAfter());
		if (exception.getRemainingAttempts() != null && response.getBody() != null) {
			response.getBody().setProperty("remainingAttempts", exception.getRemainingAttempts());
		}
		return response;
	}

	@ExceptionHandler(MaxUploadSizeExceededException.class)
	public ResponseEntity<ProblemDetail> handleMaxUploadSizeExceeded() {
		return problem(ErrorCode.FILE_TOO_LARGE);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ProblemDetail> handleUnreadableRequest() {
		return problem(ErrorCode.INVALID_REQUEST);
	}

	@ExceptionHandler({
			MethodArgumentNotValidException.class,
			HandlerMethodValidationException.class,
			MissingRequestHeaderException.class,
			MissingServletRequestPartException.class,
			MethodArgumentTypeMismatchException.class
	})
	public ResponseEntity<ProblemDetail> handleValidationException() {
		return problem(ErrorCode.INVALID_REQUEST);
	}

	@ExceptionHandler(DataAccessException.class)
	public ResponseEntity<ProblemDetail> handleDataAccessException() {
		return problem(ErrorCode.SERVICE_UNAVAILABLE);
	}

	private static ResponseEntity<ProblemDetail> problem(ErrorCode errorCode) {
		return problem(errorCode, errorCode.getMessage(), null);
	}

	private static ResponseEntity<ProblemDetail> problem(ErrorCode errorCode, String detail, Long retryAfter) {
		ProblemDetail body = ProblemDetail.forStatusAndDetail(errorCode.getStatus(), detail);
		body.setProperty("code", errorCode.getCode());
		body.setProperty("requestId", UUID.randomUUID().toString());
		ResponseEntity.BodyBuilder response = ResponseEntity.status(errorCode.getStatus())
				.cacheControl(CacheControl.noStore());
		if (errorCode == ErrorCode.AUTH_REQUIRED) {
			response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		}
		if (retryAfter != null) {
			response.header(HttpHeaders.RETRY_AFTER, retryAfter.toString());
		}
		return response.body(body);
	}
}
