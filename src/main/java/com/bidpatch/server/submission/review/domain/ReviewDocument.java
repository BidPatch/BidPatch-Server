package com.bidpatch.server.submission.review.domain;

import com.bidpatch.server.submission.document.domain.Document;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.Table;
import java.util.Objects;

@Entity
@Table(name = "review_documents")
public class ReviewDocument {

	@EmbeddedId
	private ReviewDocumentId id;

	@MapsId("reviewId")
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "review_id", nullable = false)
	private Review review;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "document_id", insertable = false, updatable = false,
			foreignKey = @ForeignKey(name = "fk_review_documents_document_id"))
	private Document document;

	protected ReviewDocument() {
	}

	public ReviewDocument(Review review, Long documentId) {
		this.review = Objects.requireNonNull(review, "review");
		this.id = new ReviewDocumentId(Objects.requireNonNull(review.getId(), "review.id"),
				Objects.requireNonNull(documentId, "documentId"));
	}

	public ReviewDocumentId getId() {
		return id;
	}

	public Review getReview() {
		return review;
	}
}
