package com.bidpatch.server.notice.g2b;

import com.bidpatch.server.notice.exception.NoticeCollectionException;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class NoticeOriginalCollector {
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(12);
	private static final int MAX_FILE_BYTES = 24 * 1024 * 1024;
	private static final long MAX_NOTICE_BYTES = 80L * 1024 * 1024;
	private static final String ORIGINAL_DIRECTORY = "g2b-public/originals";
	private static final Set<String> NOTICE_FORMATS = Set.of("pdf", "hwp", "hwpx", "doc", "docx", "odt", "rtf", "txt");
	private static final Set<String> ZIP_FORMATS = Set.of("docx", "hwpx", "xlsx", "pptx", "odt", "ods", "odp", "zip");
	private static final Set<String> OLE_FORMATS = Set.of("hwp", "doc", "xls", "ppt");
	private static final String NOTICE_DOCUMENT_KIND = "공고서";
	private static final String CONVERTED_NOTICE_DOCUMENT_KIND = "공고서(변환본)";
	private static final int MAX_DOCUMENT_KIND_LENGTH = 50;
	private static final Charset LEGACY_KOREAN_ZIP_CHARSET = Charset.forName("MS949");

	private final JsonMapper mapper = JsonMapper.builder().build();
	private final Path root;
	private final AttachmentLister attachmentLister;
	private final Transport transport;

	@Autowired
	public NoticeOriginalCollector(
			@Value("${BIDPATCH_STORAGE_ROOT:./storage}") String storageRoot,
			G2bAttachmentClient attachmentClient
	) {
		this(Path.of(storageRoot), attachmentClient::list, jdkTransport());
	}

	/** Collects only the general lookup's attachment fields, as when the attachment API has no rows. */
	NoticeOriginalCollector(Path storageRoot, Transport transport) {
		this(storageRoot, snapshot -> List.of(), transport);
	}

	NoticeOriginalCollector(Path storageRoot, AttachmentLister attachmentLister, Transport transport) {
		this.root = storageRoot.toAbsolutePath().normalize();
		this.attachmentLister = attachmentLister;
		this.transport = transport;
	}

	/**
	 * Downloads and stores the notice body and every attachment of {@code snapshot}'s revision.
	 * The attachment list comes from the attachment-only API, merged with links found only in the general
	 * lookup. The metadata hash stays based on the general lookup alone, matching the hourly comparison.
	 */
	public CollectedOriginals collect(G2bNoticeSnapshot snapshot) {
		JsonNode metadata = readMetadata(snapshot.sourceMetadataJson());
		// A failed list throws before any download: a partial list would look like an added attachment later.
		List<G2bAttachment> official = attachmentLister.list(snapshot);
		List<Reference> listed = mergeAttachments(official, listedAttachments(metadata));
		Reference body = selectBody(metadata, snapshot.sourceUrl(), listed);
		StoredDocument original = download(body, MAX_FILE_BYTES, true);
		long budget = MAX_NOTICE_BYTES - original.size();
		List<CollectedAttachment> attachments = new ArrayList<>();
		for (Reference reference : listed) {
			StoredDocument stored = original;
			if (!reference.source().equals(body.source())) {
				stored = download(reference, (int) Math.min(MAX_FILE_BYTES, budget), false);
				budget -= stored.size();
			}
			attachments.add(new CollectedAttachment(stored.resolvedFileName(), reference.source().toASCIIString(),
					stored.ref(), stored.sha256(), reference.documentKind(), reference.sourceSequence()));
		}
		return new CollectedOriginals(original.ref(),
				metadataHash(snapshot.sourceMetadataJson()),
				snapshotHash(snapshot, metadata, original, attachments), List.copyOf(attachments));
	}

	public static String metadataHash(String sourceMetadataJson) {
		String normalized = sourceMetadataJson == null ? "" : sourceMetadataJson;
		return sha256(normalized.getBytes(StandardCharsets.UTF_8));
	}

	private JsonNode readMetadata(String source) {
		if (source != null) {
			try {
				JsonNode value = mapper.readTree(source);
				if (value != null && value.isObject()) {
					return value;
				}
			} catch (JacksonException ignored) {
				// The original links must come from verified OpenAPI metadata.
			}
		}
		throw failure("NOTICE_ORIGINAL_METADATA_INVALID", "공고의 원본 링크 정보를 확인할 수 없습니다.", false);
	}

	private List<Reference> listedAttachments(JsonNode metadata) {
		Map<URI, Reference> references = new LinkedHashMap<>();
		for (int index = 1; index <= 10; index++) {
			String url = metadata.path("ntceSpecDocUrl" + index).asString("").strip();
			if (url.isEmpty()) {
				continue;
			}
			URI source = sourceUri(url);
			String rawName = metadata.path("ntceSpecFileNm" + index).asString("").strip();
			if (rawName.isEmpty()) {
				rawName = metadata.path("ntceSpecDocFileNm" + index).asString("").strip();
			}
			String fallback = "첨부파일-" + index;
			String name = fileName(rawName, fallback);
			boolean fallbackName = rawName.isEmpty() || name.equals(fallback);
			references.putIfAbsent(source, new Reference(name, fallbackName, source, null, null));
		}
		return List.copyOf(references.values());
	}

	private static List<Reference> mergeAttachments(List<G2bAttachment> official, List<Reference> general) {
		Map<URI, Reference> references = new LinkedHashMap<>();
		for (G2bAttachment attachment : official) {
			URI source = sourceUri(attachment.sourceUrl());
			String rawName = attachment.fileName() == null ? "" : attachment.fileName().strip();
			String fallback = "첨부파일-" + (attachment.sequence() == null ? references.size() + 1 : attachment.sequence());
			String name = fileName(rawName, fallback);
			references.putIfAbsent(source, new Reference(name, rawName.isEmpty() || name.equals(fallback), source,
					documentKind(attachment.documentKind()), attachment.sequence()));
		}
		// Links only in the general lookup are kept so the list never shrinks below what it used to be.
		for (Reference reference : general) {
			references.putIfAbsent(reference.source(), reference);
		}
		return List.copyOf(references.values());
	}

	private static String documentKind(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String kind = value.strip();
		return kind.length() <= MAX_DOCUMENT_KIND_LENGTH ? kind : kind.substring(0, MAX_DOCUMENT_KIND_LENGTH);
	}

	private static Reference selectBody(JsonNode metadata, String sourceUrl, List<Reference> listed) {
		List<Reference> notices = listed.stream()
				.filter(reference -> isDocumentKind(reference, NOTICE_DOCUMENT_KIND)).toList();
		if (!notices.isEmpty()) {
			return byNamePriority(notices).orElse(notices.getFirst());
		}
		Reference converted = listed.stream()
				.filter(reference -> isDocumentKind(reference, CONVERTED_NOTICE_DOCUMENT_KIND))
				.findFirst().orElse(null);
		if (converted != null) {
			return converted;
		}
		Reference named = byNamePriority(listed).orElse(null);
		if (named != null) {
			return named;
		}
		String standardUrl = metadata.path("stdNtceDocUrl").asString("").strip();
		if (!standardUrl.isEmpty()) {
			return directBody(standardUrl, listed);
		}
		return directBody(sourceUrl, listed);
	}

	private static Optional<Reference> byNamePriority(List<Reference> references) {
		return references.stream()
				.filter(reference -> bodyPriority(reference.fileName()) < Integer.MAX_VALUE)
				.min(Comparator.comparingInt(reference -> bodyPriority(reference.fileName())));
	}

	private static boolean isDocumentKind(Reference reference, String kind) {
		return reference.documentKind() != null
				&& reference.documentKind().replaceAll("\\s", "").equals(kind);
	}

	private static Reference directBody(String url, List<Reference> listed) {
		if (url == null || url.isBlank()) {
			throw failure("NOTICE_ORIGINAL_NOT_PROVIDED", "공공 공고문 링크를 확인할 수 없습니다.", false);
		}
		URI source = sourceUri(url);
		return listed.stream().filter(reference -> reference.source().equals(source)).findFirst()
				.orElseGet(() -> new Reference(fileName(source.getPath(), "공고문"), true, source, null, null));
	}

	private static URI sourceUri(String url) {
		String validated = G2bNoticeClient.safeSource(url);
		if (validated == null) {
			throw failure("NOTICE_ORIGINAL_SOURCE_INVALID", "허용된 나라장터 원본 링크를 확인할 수 없습니다.", false);
		}
		return URI.create(validated);
	}

	private static String fileName(String value, String fallback) {
		String name = Normalizer.normalize(value, Normalizer.Form.NFC).replace('\\', '/');
		name = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", "").strip();
		if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
			return fallback;
		}
		int codePoints = name.codePointCount(0, name.length());
		return codePoints <= 255 ? name : name.substring(0, name.offsetByCodePoints(0, 255));
	}

	private static int bodyPriority(String fileName) {
		String name = Normalizer.normalize(fileName, Normalizer.Form.NFKC).replaceAll("[^\\p{L}\\p{N}]", "");
		if (name.contains("비교표") || name.contains("제안요청서") || name.contains("과업지시서") || name.contains("평가표")) {
			return Integer.MAX_VALUE;
		}
		if (name.contains("정정공고") || name.contains("재공고") || name.contains("변경공고")) {
			return 0;
		}
		return name.contains("공고문") || name.contains("공고서") || name.contains("입찰공고") ? 1 : Integer.MAX_VALUE;
	}

	private StoredDocument download(Reference reference, int allowedBytes, boolean body) {
		if (allowedBytes <= 0) {
			throw tooLarge();
		}
		Download response = transport.fetch(reference.source(), allowedBytes);
		if (response.status() == 408 || response.status() == 429 || response.status() >= 500) {
			throw temporaryFailure();
		}
		byte[] bytes = response.bytes();
		if (response.status() != 200 || bytes.length == 0) {
			throw failure("NOTICE_ORIGINAL_UNAVAILABLE", "나라장터에서 공고 원본 파일을 내려받지 못했습니다.", false);
		}
		if (bytes.length > allowedBytes) {
			throw tooLarge();
		}
		String headerName = dispositionFileName(response.contentDisposition());
		String resolvedName = reference.fallbackName() && headerName != null ? headerName : reference.fileName();
		String extensionName = resolvedName.lastIndexOf('.') == -1 && headerName != null ? headerName : resolvedName;
		String extension = extensionFor(bytes, extensionName, response.contentType());
		if (extension == null || body && !NOTICE_FORMATS.contains(extension)) {
			throw failure(body ? "NOTICE_ORIGINAL_NOT_PROVIDED" : "NOTICE_ATTACHMENT_INVALID",
					body ? "공고 링크에서 검증 가능한 공고문 원본을 찾지 못했습니다."
							: "공고 첨부 링크의 응답을 원본 파일로 확인할 수 없습니다.", false);
		}
		return save(bytes, extension, resolvedName);
	}

	private StoredDocument save(byte[] bytes, String extension, String resolvedName) {
		String hash = sha256(bytes);
		String ref = ORIGINAL_DIRECTORY + "/" + hash + "." + extension;
		Path target = root.resolve(ref);
		try {
			Files.createDirectories(target.getParent());
			Path temporary = Files.createTempFile(target.getParent(), "notice-", ".tmp");
			try {
				Files.write(temporary, bytes);
				verifyArchive(temporary, extension);
				try {
					Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
				} catch (AtomicMoveNotSupportedException ex) {
					Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
				}
			} finally {
				Files.deleteIfExists(temporary);
			}
			return new StoredDocument(ref, hash, bytes.length, resolvedName);
		} catch (IOException exception) {
			throw failure("NOTICE_ORIGINAL_STORAGE_FAILED", "공고 원본을 공유 저장소에 보관하지 못했습니다.", true);
		}
	}

	private static String dispositionFileName(String header) {
		if (header == null || header.isBlank()) {
			return null;
		}
		String extended = null;
		String plain = null;
		for (String part : header.split(";")) {
			String trimmed = part.strip();
			int separator = trimmed.indexOf('=');
			if (separator <= 0) {
				continue;
			}
			String key = trimmed.substring(0, separator).strip().toLowerCase(Locale.ROOT);
			String value = trimmed.substring(separator + 1).strip();
			if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
				value = value.substring(1, value.length() - 1);
			}
			if ("filename*".equals(key)) {
				int quote = value.indexOf("''");
				String encoded = quote >= 0 ? value.substring(quote + 2) : value;
				extended = decodeHeaderFileName(encoded);
			} else if ("filename".equals(key)) {
				plain = decodeHeaderFileName(value);
			}
		}
		String selected = extended != null ? extended : plain;
		if (selected == null) {
			return null;
		}
		String sanitized = fileName(selected, "");
		return sanitized.isEmpty() ? null : sanitized;
	}

	private static String decodeHeaderFileName(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException exception) {
			return value;
		}
	}

	private static void verifyArchive(Path file, String extension) throws IOException {
		if (!ZIP_FORMATS.contains(extension)) {
			return;
		}
		String requiredEntry = switch (extension) {
			case "docx" -> "word/document.xml";
			case "hwpx" -> "Contents/content.hpf";
			case "xlsx" -> "xl/workbook.xml";
			case "pptx" -> "ppt/presentation.xml";
			case "odt", "ods", "odp" -> "content.xml";
			default -> null;
		};
		try {
			verifyEntries(file, requiredEntry, StandardCharsets.UTF_8);
		} catch (ZipException exception) {
			// Archives made by Korean Windows tools store entry names in CP949 without the UTF-8 flag.
			try {
				verifyEntries(file, requiredEntry, LEGACY_KOREAN_ZIP_CHARSET);
			} catch (ZipException legacy) {
				throw invalidArchive();
			}
		}
	}

	private static void verifyEntries(Path file, String requiredEntry, Charset charset) throws IOException {
		try (ZipFile zip = new ZipFile(file.toFile(), charset)) {
			if (zip.size() == 0 || requiredEntry != null && zip.getEntry(requiredEntry) == null) {
				throw invalidArchive();
			}
		}
	}

	private static NoticeCollectionException invalidArchive() {
		return failure("NOTICE_ORIGINAL_ARCHIVE_INVALID", "나라장터가 제공한 압축 원본의 형식을 확인할 수 없습니다.", false);
	}

	private String snapshotHash(G2bNoticeSnapshot snapshot, JsonNode metadata, StoredDocument body,
			List<CollectedAttachment> attachments) {
		ObjectNode identity = mapper.createObjectNode();
		identity.put("number", snapshot.noticeNumber());
		identity.put("revision", snapshot.officialRevision());
		identity.put("title", snapshot.title());
		identity.put("kind", snapshot.noticeKind());
		identity.put("agency", snapshot.noticeAgency());
		identity.put("demandAgency", snapshot.demandAgency());
		identity.put("publishedAt", snapshot.publishedAt() == null ? null : snapshot.publishedAt().toString());
		identity.put("deadlineAt", snapshot.bidDeadlineAt() == null ? null : snapshot.bidDeadlineAt().toString());
		for (String field : List.of("bidBeginDt", "opengDt", "reNtceYn", "cntrctCnclsMthdNm")) {
			identity.put(field, metadata.path(field).asString(""));
		}
		identity.put("body", body.sha256());
		ArrayNode files = identity.putArray("attachments");
		attachments.stream().sorted(Comparator.comparing(CollectedAttachment::fileName)
						.thenComparing(CollectedAttachment::contentSha256))
				.forEach(attachment -> files.addObject().put("name", attachment.fileName())
						.put("sha256", attachment.contentSha256()));
		return sha256(mapper.writeValueAsBytes(identity));
	}

	private static String extensionFor(byte[] bytes, String fileName, String contentType) {
		int dot = fileName.lastIndexOf('.');
		String extension = dot == -1 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
		String mime = contentType.toLowerCase(Locale.ROOT);
		if (matches(bytes, 0x25, 0x50, 0x44, 0x46, 0x2d)) {
			return "pdf";
		}
		if (matches(bytes, 0x50, 0x4b, 0x03, 0x04)) {
			return zipExtension(extension, mime);
		}
		if (matches(bytes, 0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1)) {
			if (OLE_FORMATS.contains(extension)) {
				return extension;
			}
			// G2B agencies sometimes upload legacy OLE2 HWP files with a .hwpx filename.
			if ("hwpx".equals(extension) || mime.contains("hwp")) {
				return "hwp";
			}
			if (mime.contains("msword")) {
				return "doc";
			}
			return null;
		}
		if (matches(bytes, 0x7b, 0x5c, 0x72, 0x74, 0x66)) {
			return "rtf";
		}
		if (matches(bytes, 0xff, 0xd8, 0xff)) {
			return "jpg";
		}
		if (matches(bytes, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) {
			return "png";
		}
		if (matches(bytes, 0x47, 0x49, 0x46, 0x38)) {
			return "gif";
		}
		if (matches(bytes, 0x49, 0x49, 0x2a, 0x00) || matches(bytes, 0x4d, 0x4d, 0x00, 0x2a)) {
			return "tif";
		}
		return ("txt".equals(extension) || "csv".equals(extension)) && looksLikeText(bytes, mime) ? extension : null;
	}

	private static String zipExtension(String extension, String contentType) {
		if (ZIP_FORMATS.contains(extension)) {
			return extension;
		}
		if (contentType.contains("wordprocessingml.document")) {
			return "docx";
		}
		if (contentType.contains("hwpx")) {
			return "hwpx";
		}
		if (contentType.contains("spreadsheetml.sheet")) {
			return "xlsx";
		}
		if (contentType.contains("presentationml.presentation")) {
			return "pptx";
		}
		return "zip";
	}

	private static boolean looksLikeText(byte[] bytes, String mime) {
		if (mime.contains("html") || mime.contains("json") || mime.contains("xml")) {
			return false;
		}
		int size = Math.min(bytes.length, 512);
		for (int i = 0; i < size; i++) {
			int value = bytes[i] & 0xff;
			if (value < 0x20 && value != '\t' && value != '\r' && value != '\n') {
				return false;
			}
		}
		String prefix = new String(bytes, 0, size, StandardCharsets.UTF_8).replace("\uFEFF", "").stripLeading();
		return !prefix.isBlank() && !prefix.startsWith("<") && !prefix.startsWith("{") && !prefix.startsWith("[");
	}

	private static boolean matches(byte[] bytes, int... signature) {
		if (bytes.length <= signature.length) {
			return false;
		}
		for (int i = 0; i < signature.length; i++) {
			if ((bytes[i] & 0xff) != signature[i]) {
				return false;
			}
		}
		return true;
	}

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is not available", exception);
		}
	}

	private static Transport jdkTransport() {
		HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
				.followRedirects(HttpClient.Redirect.NEVER).build();
		return (source, maxBytes) -> {
			HttpRequest request = HttpRequest.newBuilder(source).timeout(REQUEST_TIMEOUT).GET().build();
			CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request, response ->
					response.statusCode() == 200 ? new BoundedBody(maxBytes)
							: HttpResponse.BodySubscribers.replacing(new byte[0]));
			try {
				HttpResponse<byte[]> response = pending.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
				return new Download(response.statusCode(), response.headers().firstValue("Content-Type").orElse(""),
						response.body(), response.headers().firstValue("Content-Disposition").orElse(""));
			} catch (InterruptedException exception) {
				pending.cancel(true);
				Thread.currentThread().interrupt();
				throw temporaryFailure();
			} catch (TimeoutException exception) {
				pending.cancel(true);
				throw temporaryFailure();
			} catch (ExecutionException exception) {
				for (Throwable cause = exception.getCause(); cause != null; cause = cause.getCause()) {
					if (cause instanceof NoticeCollectionException limit) {
						throw limit;
					}
				}
				throw temporaryFailure();
			}
		};
	}

	private static NoticeCollectionException tooLarge() {
		return failure("NOTICE_ORIGINAL_TOO_LARGE", "공고 원본 파일이 수집 가능한 크기를 초과했습니다.", false);
	}

	private static NoticeCollectionException temporaryFailure() {
		return failure("NOTICE_ORIGINAL_TEMPORARILY_UNAVAILABLE", "나라장터 원본 파일에 일시적으로 연결할 수 없습니다.", true);
	}

	private static NoticeCollectionException failure(String code, String message, boolean retryable) {
		return new NoticeCollectionException(code, message, retryable);
	}

	private record Reference(String fileName, boolean fallbackName, URI source, String documentKind,
			Integer sourceSequence) {}
	private record StoredDocument(String ref, String sha256, int size, String resolvedFileName) {}

	public record CollectedOriginals(String documentRef, String sourceMetadataHash, String snapshotHash,
			List<CollectedAttachment> attachments) {}
	/**
	 * A stored attachment. {@code documentKind} and {@code sourceSequence} come from the attachment-only API
	 * and are {@code null} for links found only in the general lookup.
	 */
	public record CollectedAttachment(String fileName, String sourceUrl, String storageKey, String contentSha256,
			String documentKind, Integer sourceSequence) {}

	@FunctionalInterface
	interface AttachmentLister {
		List<G2bAttachment> list(G2bNoticeSnapshot snapshot);
	}

	@FunctionalInterface
	interface Transport {
		Download fetch(URI source, int maxBytes);
	}

	record Download(int status, String contentType, byte[] bytes, String contentDisposition) {
		Download(int status, String contentType, byte[] bytes) {
			this(status, contentType, bytes, "");
		}
	}

	private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
		private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
		private final int limit;
		private Flow.Subscription subscription;
		private long received;

		private BoundedBody(int limit) {
			this.limit = limit;
		}

		@Override
		public CompletionStage<byte[]> getBody() {
			return delegate.getBody();
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			this.subscription = subscription;
			delegate.onSubscribe(subscription);
		}

		@Override
		public void onNext(List<ByteBuffer> buffers) {
			for (ByteBuffer buffer : buffers) {
				received += buffer.remaining();
			}
			if (received > limit) {
				delegate.onError(tooLarge());
				subscription.cancel();
				return;
			}
			delegate.onNext(buffers);
		}

		@Override
		public void onError(Throwable throwable) {
			delegate.onError(throwable);
		}

		@Override
		public void onComplete() {
			delegate.onComplete();
		}
	}
}
