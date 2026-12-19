package com.bidpatch.server.mail.exception;

public class EmailDeliveryException extends RuntimeException {
	public EmailDeliveryException(String message, Throwable cause) {
		super(message, cause);
	}
}
