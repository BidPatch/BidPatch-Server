package com.bidpatch.server.user.controller;

import com.bidpatch.server.user.service.UserException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.UUID;

@RestControllerAdvice(basePackages = "com.bidpatch.server.user.controller")
class UserExceptionHandler {
	@ExceptionHandler(UserException.class)
	ResponseEntity<ProblemDetail> handle(UserException ex) {
		ProblemDetail body = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
		body.setProperty("code", ex.getCode());
		body.setProperty("requestId", UUID.randomUUID().toString());
		ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getStatus()).cacheControl(CacheControl.noStore());
		if ("AUTH_REQUIRED".equals(ex.getCode())) {
			response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		}
		if (ex.getRetryAfter() != null) {
			response.header(HttpHeaders.RETRY_AFTER, ex.getRetryAfter().toString());
		}
		return response.body(body);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<ProblemDetail> invalidRequest() {
		return handle(UserException.invalidRequest());
	}

	@ExceptionHandler(DataAccessException.class)
	ResponseEntity<ProblemDetail> unavailable() {
		return handle(new UserException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
				"잠시 후 다시 시도해 주세요."));
	}
}
