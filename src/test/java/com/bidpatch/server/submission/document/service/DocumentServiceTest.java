package com.bidpatch.server.submission.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.submission.document.domain.Document;
import com.bidpatch.server.submission.document.dto.DocumentPageResponse;
import com.bidpatch.server.submission.document.dto.UploadDocumentResponse;
import com.bidpatch.server.submission.document.repository.DocumentRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

class DocumentServiceTest {

	@TempDir
	Path storageRoot;

	private TrackedNoticeRepository trackedNoticeRepository;
	private DocumentRepository documentRepository;
	private DocumentStorage documentStorage;
	private DocumentService documentService;

	@BeforeEach
	void setUp() {
		trackedNoticeRepository = mock(TrackedNoticeRepository.class);
		documentRepository = mock(DocumentRepository.class);
		documentStorage = new DocumentStorage(storageRoot, 200, 300);
		documentService = new DocumentService(
				trackedNoticeRepository,
				documentRepository,
				documentStorage,
				TransactionOperations.withoutTransaction()
		);
	}

	@Test
	void rejectsInvalidParametersAndUnauthorizedTrackedNoticeBeforeTouchingStorage() {
		MockMultipartFile pdf = pdfFile("doc.pdf", 40);

		assertError(() -> documentService.uploadDocument(1L, 10L, "has space", null, pdf),
				HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
		assertError(() -> documentService.uploadDocument(1L, 10L, "key-1", 0L, pdf),
				HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
		assertError(() -> documentService.getDocuments(1L, 10L, 0, null),
				HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
		assertError(() -> documentService.getDocuments(1L, 10L, 101, null),
				HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
		assertError(() -> documentService.getDocuments(1L, 10L, 20, 0L),
				HttpStatus.BAD_REQUEST, "INVALID_REQUEST");

		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(10L, 1L)).thenReturn(Optional.empty());
		assertError(() -> documentService.uploadDocument(1L, 10L, "key-1", null, pdf),
				HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
		assertThat(Files.exists(storageRoot.resolve("user-documents/10"))).isFalse();
	}

	@Test
	void enforcesNoticeTotalSizeBudgetAndSubtractsReplacedFileSize() {
		TrackedNotice tracked = activeTrackedNotice(10L, 1L);
		Document existingDoc = persistedDocument(50L, 10L, null, "old.pdf", 180L, null);
		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(10L, 1L)).thenReturn(Optional.of(tracked));
		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(10L, 1L))
				.thenReturn(Optional.of(tracked));
		when(documentRepository.findByTrackedNoticeIdAndIdempotencyKey(10L, "key-over")).thenReturn(Optional.empty());
		when(documentRepository.findByTrackedNoticeIdAndIdempotencyKey(10L, "key-replace")).thenReturn(Optional.empty());
		when(documentRepository.findByIdAndTrackedNoticeId(50L, 10L)).thenReturn(Optional.of(existingDoc));
		when(documentRepository.existsByReplacesDocument_Id(50L)).thenReturn(false);
		when(documentRepository.sumCurrentSizeBytes(10L)).thenReturn(250L);

		// Adding 60 bytes to 250 bytes exceeds 300-byte notice budget.
		assertError(() -> documentService.uploadDocument(1L, 10L, "key-over", null, pdfFile("new.pdf", 60)),
				HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE");

		// Replacing 180-byte file with 190-byte file brings total to 260 <= 300 bytes -> succeeds.
		when(documentRepository.saveAndFlush(any(Document.class))).thenAnswer(invocation -> {
			Document saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 51L);
			return saved;
		});
		UploadDocumentResponse replaced = documentService.uploadDocument(
				1L, 10L, "key-replace", 50L, pdfFile("updated.pdf", 190));
		assertThat(replaced.document().id()).isEqualTo("51");
		assertThat(replaced.document().replacesDocumentId()).isEqualTo("50");
		assertThat(replaced.document().isCurrent()).isTrue();
	}

	@Test
	void rejectsReplacingDeletedOrSupersededDocumentAndCleansUpOnPersistenceFailure() throws Exception {
		TrackedNotice tracked = activeTrackedNotice(10L, 1L);
		Document deletedDoc = persistedDocument(60L, 10L, null, "del.pdf", 50L, Instant.now());
		Document supersededDoc = persistedDocument(61L, 10L, null, "old.pdf", 50L, null);
		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(10L, 1L)).thenReturn(Optional.of(tracked));
		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(10L, 1L))
				.thenReturn(Optional.of(tracked));
		when(documentRepository.findByTrackedNoticeIdAndIdempotencyKey(eq(10L), any())).thenReturn(Optional.empty());
		when(documentRepository.findByIdAndTrackedNoticeId(60L, 10L)).thenReturn(Optional.of(deletedDoc));
		when(documentRepository.findByIdAndTrackedNoticeId(61L, 10L)).thenReturn(Optional.of(supersededDoc));
		when(documentRepository.existsByReplacesDocument_Id(61L)).thenReturn(true);

		assertError(() -> documentService.uploadDocument(1L, 10L, "key-del", 60L, pdfFile("a.pdf", 40)),
				HttpStatus.CONFLICT, "DOCUMENT_NOT_CURRENT");
		assertError(() -> documentService.uploadDocument(1L, 10L, "key-sup", 61L, pdfFile("b.pdf", 40)),
				HttpStatus.CONFLICT, "DOCUMENT_NOT_CURRENT");
		// Invalid replacement targets are rejected before staging any file to disk.
		assertThat(Files.exists(storageRoot.resolve("user-documents/10"))).isFalse();

		when(documentRepository.sumCurrentSizeBytes(10L)).thenReturn(0L);
		when(documentRepository.saveAndFlush(any(Document.class))).thenThrow(new IllegalStateException("db failure"));
		assertThatThrownBy(() -> documentService.uploadDocument(1L, 10L, "key-fail", null, pdfFile("c.pdf", 40)))
				.isInstanceOf(IllegalStateException.class);

		try (Stream<Path> files = Files.list(storageRoot.resolve("user-documents/10"))) {
			assertThat(files).isEmpty();
		}
	}

	@Test
	void computesIsCurrentAndNextCursorAndHandlesIdempotentSoftDelete() {
		TrackedNotice tracked = activeTrackedNotice(10L, 1L);
		Document doc1 = persistedDocument(1L, 10L, null, "v1.pdf", 30L, null);
		Document doc2 = persistedDocument(2L, 10L, doc1, "v2.pdf", 40L, null);
		Document doc3 = persistedDocument(3L, 10L, null, "other.pdf", 50L, null);

		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNull(10L, 1L)).thenReturn(Optional.of(tracked));
		when(documentRepository.findByTrackedNoticeIdAndDeletedAtIsNullOrderByIdDesc(10L, PageRequest.of(0, 3)))
				.thenReturn(List.of(doc3, doc2, doc1));
		when(documentRepository.findSupersededDocumentIds(List.of(3L, 2L))).thenReturn(Set.of());

		DocumentPageResponse page = documentService.getDocuments(1L, 10L, 2, null);
		assertThat(page.items()).hasSize(2);
		assertThat(page.items().get(0).id()).isEqualTo("3");
		assertThat(page.items().get(0).isCurrent()).isTrue();
		assertThat(page.items().get(1).id()).isEqualTo("2");
		assertThat(page.items().get(1).replacesDocumentId()).isEqualTo("1");
		assertThat(page.items().get(1).isCurrent()).isTrue();
		assertThat(page.nextCursor()).isEqualTo("2");

		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(10L, 1L))
				.thenReturn(Optional.of(tracked));
		when(documentRepository.findByIdAndTrackedNoticeId(2L, 10L)).thenReturn(Optional.of(doc2));
		documentService.deleteDocument(1L, 10L, 2L);
		Instant firstDeletedAt = doc2.getDeletedAt();
		assertThat(firstDeletedAt).isNotNull();

		documentService.deleteDocument(1L, 10L, 2L);
		assertThat(doc2.getDeletedAt()).isEqualTo(firstDeletedAt);

		assertError(() -> documentService.downloadDocument(1L, 10L, 2L),
				HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
		verify(documentRepository, never()).delete(any());
	}

	private static TrackedNotice activeTrackedNotice(Long id, Long userId) {
		TrackedNotice tracked = new TrackedNotice(userId, 99L, Instant.now(), null);
		ReflectionTestUtils.setField(tracked, "id", id);
		return tracked;
	}

	private static Document persistedDocument(
			Long id,
			Long trackedNoticeId,
			Document replaces,
			String fileName,
			long sizeBytes,
			Instant deletedAt
	) {
		Document doc = new Document(
				trackedNoticeId,
				replaces,
				fileName,
				DocumentStorage.PDF_MEDIA_TYPE,
				sizeBytes,
				"user-documents/" + trackedNoticeId + "/" + id + ".pdf",
				"key-" + id,
				"0".repeat(64),
				Instant.now(),
				deletedAt
		);
		ReflectionTestUtils.setField(doc, "id", id);
		return doc;
	}

	private static MockMultipartFile pdfFile(String name, int size) {
		byte[] bytes = new byte[size];
		byte[] prefix = "%PDF-1.4\n".getBytes(StandardCharsets.UTF_8);
		System.arraycopy(prefix, 0, bytes, 0, prefix.length);
		for (int i = prefix.length; i < size; i++) {
			bytes[i] = 'a';
		}
		return new MockMultipartFile("file", name, "application/pdf", bytes);
	}

	private static void assertError(Runnable action, HttpStatus status, String code) {
		assertThatThrownBy(action::run)
				.isInstanceOf(ApplicationException.class)
				.satisfies(throwable -> {
					ApplicationException exception = (ApplicationException) throwable;
					assertThat(exception.getStatus()).isEqualTo(status);
					assertThat(exception.getCode()).isEqualTo(code);
				});
	}
}
