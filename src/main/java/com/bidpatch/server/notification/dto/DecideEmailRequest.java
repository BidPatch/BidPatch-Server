package com.bidpatch.server.notification.dto;

import com.bidpatch.server.mail.outbox.EmailOutbox;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record DecideEmailRequest(
		@NotNull EmailOutbox.Action action,
		@NotNull @PositiveOrZero Long revision
) {
}
