package com.bidpatch.server.submission.document.service;

import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.shared.exception.ErrorCode;
import com.bidpatch.server.submission.document.dto.DownloadedDocument;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
public class DocumentStorage {

	public static final long DEFAULT_MAX_FILE_BYTES = 300L * 1024 * 1024;
	public static final long DEFAULT_MAX_NOTICE_BYTES = 300L * 1024 * 1024;
	public static final String PDF_MEDIA_TYPE = "application/pdf";

	private static final String DOCUMENTS_DIRECTORY = "user-documents";
	private static final byte[] PDF_SIGNATURE = {'%', 'P', 'D', 'F', '-'};
	private static final int STREAM_BUFFER_BYTES = 64 * 1024;
	private static final int MAX_FILE_NAME_CODE_POINTS = 255;

	private final Path storageRoot;
	private final long maxFileBytes;
	private final long maxNoticeBytes;

	@Autowired
	public DocumentStorage(
			@Value("${BIDPATCH_STORAGE_ROOT:./storage}") String storageRoot,
			@Value("${bidpatch.documents.max-file-bytes:314572800}") long maxFileBytes,
			@Value("${bidpatch.documents.max-notice-bytes:314572800}") long maxNoticeBytes
	) {
		this(Path.of(storageRoot), maxFileBytes, maxNoticeBytes);
	}

	public DocumentStorage(Path storageRoot, long maxFileBytes, long maxNoticeBytes) {
		if (maxFileBytes <= 0 || maxNoticeBytes <= 0) {
			throw new IllegalArgumentException("Document size limits must be positive");
		}
		this.storageRoot = storageRoot.toAbsolutePath().normalize();
		this.maxFileBytes = maxFileBytes;
		this.maxNoticeBytes = maxNoticeBytes;
	}

	public long maxFileBytes() {
		return maxFileBytes;
	}

	public long maxNoticeBytes() {
		return maxNoticeBytes;
	}

	public StagedDocument stagePdf(Long trackedNoticeId, MultipartFile file) {
		if (file == null) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "업로드할 파일을 선택해 주세요.");
		}
		String fileName = sanitizePdfFileName(file.getOriginalFilename());
		long declaredSize = file.getSize();
		if (declaredSize > maxFileBytes) {
			throw new ApplicationException(ErrorCode.FILE_TOO_LARGE);
		}

		Path noticeDirectory = noticeDirectory(trackedNoticeId);
		Path stagingPath = null;
		try {
			Files.createDirectories(noticeDirectory);
			stagingPath = Files.createTempFile(noticeDirectory, "upload-", ".tmp");
			MessageDigest sha256 = sha256Digest();
			byte[] buffer = new byte[STREAM_BUFFER_BYTES];
			byte[] header = new byte[PDF_SIGNATURE.length];
			int headerRead = 0;
			long totalBytes = 0;

			try (InputStream input = file.getInputStream(); OutputStream output = Files.newOutputStream(stagingPath)) {
				int read;
				while ((read = input.read(buffer)) != -1) {
					if (read == 0) {
						continue;
					}
					totalBytes += read;
					if (totalBytes > maxFileBytes) {
						throw new ApplicationException(ErrorCode.FILE_TOO_LARGE);
					}
					if (headerRead < PDF_SIGNATURE.length) {
						int copyLength = Math.min(read, PDF_SIGNATURE.length - headerRead);
						System.arraycopy(buffer, 0, header, headerRead, copyLength);
						headerRead += copyLength;
					}
					sha256.update(buffer, 0, read);
					output.write(buffer, 0, read);
				}
			}

			if (totalBytes == 0) {
				throw new ApplicationException(ErrorCode.INVALID_REQUEST, "내용이 비어 있는 파일은 업로드할 수 없습니다.");
			}
			if (headerRead < PDF_SIGNATURE.length || totalBytes <= PDF_SIGNATURE.length
					|| !Arrays.equals(header, PDF_SIGNATURE)) {
				throw new ApplicationException(ErrorCode.UNSUPPORTED_FILE_TYPE);
			}

			String contentSha256 = HexFormat.of().formatHex(sha256.digest());
			return new StagedDocument(fileName, PDF_MEDIA_TYPE, totalBytes, contentSha256, stagingPath);
		} catch (ApplicationException exception) {
			deleteQuietly(stagingPath);
			throw exception;
		} catch (IOException exception) {
			deleteQuietly(stagingPath);
			throw storageUnavailable();
		}
	}

	public CommittedFile commitStaged(Long trackedNoticeId, StagedDocument staged) {
		String storageKey = DOCUMENTS_DIRECTORY + "/" + trackedNoticeId + "/" + UUID.randomUUID() + ".pdf";
		Path target = storageRoot.resolve(storageKey).normalize();
		if (!target.startsWith(storageRoot)) {
			throw storageUnavailable();
		}
		try {
			Files.createDirectories(target.getParent());
			try {
				Files.move(staged.stagingPath(), target, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException exception) {
				Files.move(staged.stagingPath(), target);
			}
			return new CommittedFile(storageKey, target);
		} catch (IOException exception) {
			throw storageUnavailable();
		}
	}

	public DownloadedDocument loadResource(String storageKey, String fileName) {
		if (storageKey == null || storageKey.isBlank()) {
			throw documentNotFound();
		}
		try {
			Path root = storageRoot.toRealPath();
			Path relative = Path.of(storageKey);
			Path resolved = root.resolve(relative).normalize();
			if (relative.isAbsolute() || !resolved.startsWith(root)) {
				throw documentNotFound();
			}
			Path file = resolved.toRealPath();
			if (!file.startsWith(root) || !Files.isRegularFile(file)) {
				throw documentNotFound();
			}
			long sizeBytes = Files.size(file);
			return new DownloadedDocument(fileName, sizeBytes, new FileSystemResource(file));
		} catch (IOException | InvalidPathException exception) {
			throw documentNotFound();
		}
	}

	public void deleteQuietly(Path path) {
		if (path == null) {
			return;
		}
		try {
			Files.deleteIfExists(path);
		} catch (IOException ignored) {
			// Best-effort cleanup for staging or rolled-back files.
		}
	}

	private Path noticeDirectory(Long trackedNoticeId) {
		Path directory = storageRoot.resolve(DOCUMENTS_DIRECTORY).resolve(trackedNoticeId.toString()).normalize();
		if (!directory.startsWith(storageRoot)) {
			throw storageUnavailable();
		}
		return directory;
	}

	private static String sanitizePdfFileName(String rawName) {
		if (rawName == null) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "파일 이름이 올바르지 않습니다.");
		}
		String normalized = Normalizer.normalize(rawName, Normalizer.Form.NFC).replace('\\', '/');
		String baseName = normalized.substring(normalized.lastIndexOf('/') + 1)
				.replaceAll("\\p{Cntrl}", "")
				.strip();
		if (baseName.isEmpty() || ".".equals(baseName) || "..".equals(baseName)
				|| baseName.codePointCount(0, baseName.length()) > MAX_FILE_NAME_CODE_POINTS) {
			throw new ApplicationException(ErrorCode.INVALID_REQUEST, "파일 이름이 올바르지 않습니다.");
		}
		String lower = baseName.toLowerCase(Locale.ROOT);
		if (!lower.endsWith(".pdf") || baseName.length() <= 4) {
			throw new ApplicationException(ErrorCode.UNSUPPORTED_FILE_TYPE, "PDF(.pdf) 파일만 업로드할 수 있습니다.");
		}
		return baseName;
	}

	private static MessageDigest sha256Digest() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	public record StagedDocument(
			String fileName,
			String mediaType,
			long sizeBytes,
			String contentSha256,
			Path stagingPath
	) {}

	public record CommittedFile(String storageKey, Path filePath) {}

	private static ApplicationException documentNotFound() {
		return new ApplicationException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 서류 또는 추적 공고를 찾을 수 없습니다.");
	}

	private static ApplicationException storageUnavailable() {
		return new ApplicationException(ErrorCode.SERVICE_UNAVAILABLE, "서류 파일을 저장할 수 없습니다. 잠시 후 다시 시도해 주세요.");
	}
}
