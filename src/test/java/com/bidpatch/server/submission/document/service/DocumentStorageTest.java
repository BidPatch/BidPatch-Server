package com.bidpatch.server.submission.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.submission.document.dto.DownloadedDocument;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

class DocumentStorageTest {

	@TempDir
	Path storageRoot;

	@Test
	void stagesCommitsAndLoadsValidPdfStreamingFile() throws Exception {
		DocumentStorage storage = new DocumentStorage(storageRoot, 1024, 2048);
		byte[] pdfBytes = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes(StandardCharsets.UTF_8);
		String nfdName = Normalizer.normalize("../folder\\실적증명서.PDF", Normalizer.Form.NFD);
		MockMultipartFile upload = new MockMultipartFile("file", nfdName, "application/octet-stream", pdfBytes);

		DocumentStorage.StagedDocument staged = storage.stagePdf(42L, upload);
		assertThat(staged.fileName()).isEqualTo(Normalizer.normalize("실적증명서.PDF", Normalizer.Form.NFC));
		assertThat(staged.mediaType()).isEqualTo(DocumentStorage.PDF_MEDIA_TYPE);
		assertThat(staged.sizeBytes()).isEqualTo(pdfBytes.length);
		assertThat(staged.contentSha256()).isEqualTo(sha256(pdfBytes));
		assertThat(Files.exists(staged.stagingPath())).isTrue();

		DocumentStorage.CommittedFile committed = storage.commitStaged(42L, staged);
		assertThat(committed.storageKey()).startsWith("user-documents/42/").endsWith(".pdf");
		assertThat(Files.exists(staged.stagingPath())).isFalse();
		assertThat(Files.exists(committed.filePath())).isTrue();

		DownloadedDocument loaded = storage.loadResource(committed.storageKey(), staged.fileName());
		assertThat(loaded.fileName()).isEqualTo(staged.fileName());
		assertThat(loaded.sizeBytes()).isEqualTo(pdfBytes.length);
		assertThat(loaded.resource().getContentAsByteArray()).isEqualTo(pdfBytes);
	}

	@Test
	void rejectsNonPdfExtensionFakePdfEmptyFileAndOversizedStreamWithoutLeavingTempFiles() throws Exception {
		DocumentStorage storage = new DocumentStorage(storageRoot, 64, 128);

		assertDocumentError(
				() -> storage.stagePdf(10L, new MockMultipartFile("file", "proposal.docx", "application/pdf",
						"%PDF-1.4\nbody".getBytes(StandardCharsets.UTF_8))),
				HttpStatus.UNSUPPORTED_MEDIA_TYPE,
				"UNSUPPORTED_FILE_TYPE"
		);
		assertDocumentError(
				() -> storage.stagePdf(10L, new MockMultipartFile("file", ".pdf", "application/pdf",
						"%PDF-1.4\nbody".getBytes(StandardCharsets.UTF_8))),
				HttpStatus.UNSUPPORTED_MEDIA_TYPE,
				"UNSUPPORTED_FILE_TYPE"
		);
		assertDocumentError(
				() -> storage.stagePdf(10L, new MockMultipartFile("file", "fake.pdf", "application/pdf",
						"<html>not a pdf</html>".getBytes(StandardCharsets.UTF_8))),
				HttpStatus.UNSUPPORTED_MEDIA_TYPE,
				"UNSUPPORTED_FILE_TYPE"
		);
		assertDocumentError(
				() -> storage.stagePdf(10L, new MockMultipartFile("file", "header-only.pdf", "application/pdf",
						"%PDF-".getBytes(StandardCharsets.UTF_8))),
				HttpStatus.UNSUPPORTED_MEDIA_TYPE,
				"UNSUPPORTED_FILE_TYPE"
		);
		assertDocumentError(
				() -> storage.stagePdf(10L, new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0])),
				HttpStatus.BAD_REQUEST,
				"INVALID_REQUEST"
		);

		byte[] oversized = new byte[65];
		System.arraycopy("%PDF-".getBytes(StandardCharsets.UTF_8), 0, oversized, 0, 5);
		assertDocumentError(
				() -> storage.stagePdf(10L, new MockMultipartFile("file", "big.pdf", "application/pdf", oversized)),
				HttpStatus.CONTENT_TOO_LARGE,
				"FILE_TOO_LARGE"
		);
		// Streaming limit still enforces maxFileBytes even when getSize() reports unknown (-1).
		assertDocumentError(
				() -> storage.stagePdf(10L, unknownSizeMultipart("stream-big.pdf", oversized)),
				HttpStatus.CONTENT_TOO_LARGE,
				"FILE_TOO_LARGE"
		);

		Path noticeDir = storageRoot.resolve("user-documents/10");
		if (Files.exists(noticeDir)) {
			try (Stream<Path> files = Files.list(noticeDir)) {
				assertThat(files).isEmpty();
			}
		}
	}

	@Test
	void rejectsTraversalOrMissingFilesOnLoadResource() throws Exception {
		DocumentStorage storage = new DocumentStorage(storageRoot, 1024, 2048);
		Path outside = storageRoot.getParent().resolve("outside-secret-" + System.nanoTime() + ".pdf");
		Files.writeString(outside, "%PDF-1.4\nsecret");
		try {
			assertDocumentError(
					() -> storage.loadResource("../" + outside.getFileName(), "secret.pdf"),
					HttpStatus.NOT_FOUND,
					"RESOURCE_NOT_FOUND"
			);
			assertDocumentError(
					() -> storage.loadResource(outside.toAbsolutePath().toString(), "secret.pdf"),
					HttpStatus.NOT_FOUND,
					"RESOURCE_NOT_FOUND"
			);
			assertDocumentError(
					() -> storage.loadResource("user-documents/99/missing.pdf", "missing.pdf"),
					HttpStatus.NOT_FOUND,
					"RESOURCE_NOT_FOUND"
			);
		} finally {
			Files.deleteIfExists(outside);
		}
	}

	private static void assertDocumentError(Runnable action, HttpStatus status, String code) {
		assertThatThrownBy(action::run)
				.isInstanceOf(ApplicationException.class)
				.satisfies(throwable -> {
					ApplicationException exception = (ApplicationException) throwable;
					assertThat(exception.getStatus()).isEqualTo(status);
					assertThat(exception.getCode()).isEqualTo(code);
				});
	}

	private static MultipartFile unknownSizeMultipart(String fileName, byte[] bytes) {
		return new MultipartFile() {
			@Override
			public String getName() {
				return "file";
			}

			@Override
			public String getOriginalFilename() {
				return fileName;
			}

			@Override
			public String getContentType() {
				return "application/pdf";
			}

			@Override
			public boolean isEmpty() {
				return bytes.length == 0;
			}

			@Override
			public long getSize() {
				return -1;
			}

			@Override
			public byte[] getBytes() {
				return bytes;
			}

			@Override
			public InputStream getInputStream() {
				return new ByteArrayInputStream(bytes);
			}

			@Override
			public void transferTo(File dest) throws IOException {
				Files.write(dest.toPath(), bytes);
			}
		};
	}

	private static String sha256(byte[] bytes) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
	}
}
