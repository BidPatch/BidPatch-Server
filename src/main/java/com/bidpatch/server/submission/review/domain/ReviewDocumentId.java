package com.bidpatch.server.submission.review.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public record ReviewDocumentId(@Column(name = "review_id") Long reviewId, @Column(name = "document_id") Long documentId) {
}
