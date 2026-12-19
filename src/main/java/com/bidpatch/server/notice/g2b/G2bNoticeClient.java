package com.bidpatch.server.notice.g2b;

import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.exception.G2bLookupException.Reason;
import com.bidpatch.server.notice.exception.G2bLookupException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class G2bNoticeClient {
	static final String BASE_URL = "https://apis.data.go.kr/1230000/ad/BidPublicInfoService02/";
	private static final Pattern NOTICE_NUMBER = Pattern.compile("[A-Za-z0-9-]{1,64}");
	private static final Pattern REVISION = Pattern.compile("[0-9]{1,3}");
	private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
	private static final int PAGE_SIZE = 100;
	private static final int MAX_PAGES = 5;
	private static final Set<Integer> AUTH_CODES = Set.of(20, 30, 31, 32, 33);
	private static final Set<Integer> RETRY_CODES = Set.of(1, 2, 4, 5, 22, 99);
	private static final List<DateTimeFormatter> LOCAL_TIME_FORMATS = List.of(
			DateTimeFormatter.ISO_LOCAL_DATE_TIME,
			DateTimeFormatter.ofPattern("uuuuMMddHHmmss"),
			DateTimeFormatter.ofPattern("uuuuMMddHHmm")
	);
	private static final List<String> METADATA_FIELDS = List.of(
			"bidNtceNo", "bidNtceOrd", "bidNtceNm", "ntceKindNm", "ntceInsttNm", "dminsttNm",
			"bidNtceDt", "bidClseDt", "chgDt", "bidBeginDt", "opengDt", "rgstDt", "reNtceYn", "cntrctCnclsMthdNm"
	);

	private final String serviceKey;
	private final Clock clock;
	private final JsonMapper mapper = JsonMapper.builder().build();
	private final Transport transport;
	private final G2bLookupPolicy policy;

	@Autowired
	public G2bNoticeClient(
			@Value("${BIDPATCH_G2B_SERVICE_KEY:}") String serviceKey,
			Optional<G2bLookupPolicy> policy
	) {
		this(serviceKey, Clock.systemUTC(), jdkTransport(), policy.orElse(G2bLookupPolicy.NONE));
	}

	G2bNoticeClient(String serviceKey, Clock clock, Transport transport) {
		this(serviceKey, clock, transport, G2bLookupPolicy.NONE);
	}

	G2bNoticeClient(String serviceKey, Clock clock, Transport transport, G2bLookupPolicy policy) {
		this.serviceKey = serviceKey.strip();
		this.clock = clock;
		this.transport = transport;
		this.policy = policy;
	}

	public boolean isConfigured() {
		return !serviceKey.isEmpty();
	}

	public Optional<G2bNoticeSnapshot> lookupLatest(String noticeNumber, String observedRevision) {
		return lookupLatest(noticeNumber, null, observedRevision);
	}

	public Optional<G2bNoticeSnapshot> lookupLatest(
			String noticeNumber,
			Notice.ProcurementRoute knownRoute,
			String observedRevision
	) {
		if (!isConfigured()) {
			throw failure(Reason.CONFIGURATION_REQUIRED);
		}
		if (noticeNumber == null || !NOTICE_NUMBER.matcher(noticeNumber).matches()) {
			throw failure(Reason.INVALID_RESPONSE);
		}
		int observed = observedRevision == null || observedRevision.isBlank() ? -1 : revision(observedRevision);
		List<NoticeRoute> routes = knownRoute != null
				? List.of(NoticeRoute.forProcurementRoute(knownRoute))
				: List.of(NoticeRoute.values());
		for (NoticeRoute route : routes) {
			JsonNode latest = lookup(route, noticeNumber);
			if (latest != null) {
				if (revision(text(latest, "bidNtceOrd")) < observed) {
					throw failure(Reason.STALE_REVISION);
				}
				return Optional.of(snapshot(route, latest));
			}
		}
		return Optional.empty();
	}

	private JsonNode lookup(NoticeRoute route, String noticeNumber) {
		JsonNode latest = null;
		// An incomplete view can hide a newer, cancelled, or extended notice.
		for (JsonNode row : readAllRows(route.operation, "bidNtceNo=" + encode(noticeNumber))) {
			if (!hidden(row, noticeNumber)) {
				latest = newer(latest, row, noticeNumber);
			}
		}
		return latest;
	}

	/** Malformed rows are not hidden so that {@link #newer} still rejects them. */
	private boolean hidden(JsonNode row, String noticeNumber) {
		return row.isObject()
				&& noticeNumber.equals(text(row, "bidNtceNo"))
				&& !policy.isVisible(noticeNumber, revision(text(row, "bidNtceOrd")));
	}

	/**
	 * Reads every row of an OpenAPI operation, failing when the pages end before {@code totalCount}.
	 * The query must not contain paging, type, or key parameters.
	 */
	List<JsonNode> readAllRows(String operation, String query) {
		List<JsonNode> rows = new ArrayList<>();
		for (int page = 1; page <= MAX_PAGES; page++) {
			JsonNode body = readBody(transport.get(requestUri(operation, query, page)));
			rows.addAll(rows(body));
			int total = body.path("totalCount").asInt(-1);
			if (total < 0) {
				throw failure(Reason.INVALID_RESPONSE);
			}
			if (rows.size() >= total) {
				return rows;
			}
		}
		throw failure(Reason.INVALID_RESPONSE);
	}

	private static List<JsonNode> rows(JsonNode body) {
		JsonNode items = body.path("items");
		if (items.isObject()) {
			items = items.path("item");
		}
		if (items.isArray()) {
			List<JsonNode> rows = new ArrayList<>();
			items.forEach(rows::add);
			return rows;
		}
		if (items.isObject()) {
			return List.of(items);
		}
		if (items.isMissingNode() || items.isNull() || items.isString() && items.asString().isBlank()) {
			if (body.path("totalCount").asInt(-1) != 0) {
				throw failure(Reason.INVALID_RESPONSE);
			}
			return List.of();
		}
		throw failure(Reason.INVALID_RESPONSE);
	}

	private static JsonNode newer(JsonNode latest, JsonNode row, String noticeNumber) {
		if (!row.isObject() || text(row, "bidNtceNo") == null) {
			throw failure(Reason.INVALID_RESPONSE);
		}
		if (!noticeNumber.equals(text(row, "bidNtceNo"))) {
			return latest;
		}
		int current = revision(text(row, "bidNtceOrd"));
		if (latest == null || current > revision(text(latest, "bidNtceOrd"))) {
			return row;
		}
		return latest;
	}

	private URI requestUri(String operation, String query, int page) {
		if (!isConfigured()) {
			throw failure(Reason.CONFIGURATION_REQUIRED);
		}
		String key;
		try {
			// Both the encoded and decoded keys are offered on data.go.kr.
			key = URLDecoder.decode(serviceKey.replace("+", "%2B"), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException exception) {
			throw failure(Reason.CONFIGURATION_REQUIRED);
		}
		return URI.create(BASE_URL + operation + "?inqryDiv=2&" + query
				+ "&pageNo=" + page + "&numOfRows=" + PAGE_SIZE + "&type=json&serviceKey=" + encode(key));
	}

	private JsonNode readBody(ApiResponse response) {
		if (response.statusCode == 401 || response.statusCode == 403) {
			throw failure(Reason.AUTHENTICATION_FAILED);
		}
		if (response.statusCode == 429 || response.statusCode >= 500) {
			throw failure(Reason.UPSTREAM_UNAVAILABLE);
		}
		if (response.statusCode < 200 || response.statusCode >= 300) {
			throw failure(Reason.INVALID_RESPONSE);
		}

		JsonNode root;
		try {
			root = mapper.readTree(response.payload);
		} catch (JacksonException exception) {
			throw failure(Reason.INVALID_RESPONSE);
		}
		if (root == null) {
			throw failure(Reason.INVALID_RESPONSE);
		}
		JsonNode envelope = root.path("response");
		int code = envelope.path("header").path("resultCode").asInt(-1);
		if (code < 0) {
			code = root.path("OpenAPI_ServiceResponse").path("cmmMsgHeader").path("returnReasonCode").asInt(-1);
		}
		if (AUTH_CODES.contains(code)) {
			throw failure(Reason.AUTHENTICATION_FAILED);
		}
		if (RETRY_CODES.contains(code)) {
			throw failure(Reason.UPSTREAM_UNAVAILABLE);
		}
		if (code == 3) {
			return mapper.createObjectNode().put("totalCount", 0);
		}
		JsonNode body = envelope.path("body");
		if (code != 0 || !body.isObject()) {
			throw failure(Reason.INVALID_RESPONSE);
		}
		return body;
	}

	private G2bNoticeSnapshot snapshot(NoticeRoute route, JsonNode row) {
		String title = text(row, "bidNtceNm");
		if (title == null || title.length() > 500) {
			throw failure(Reason.INVALID_RESPONSE);
		}
		String officialRevision = String.format(Locale.ROOT, "%03d", revision(text(row, "bidNtceOrd")));
		String kind = text(row, "ntceKindNm");
		String source = Optional.ofNullable(safeSource(text(row, "bidNtceDtlUrl")))
				.orElseGet(() -> safeSource(text(row, "bidNtceUrl")));
		Instant deadline = time(text(row, "bidClseDt"));
		Notice.Status status = status(kind, deadline);
		ObjectNode metadata = mapper.createObjectNode();
		for (String field : METADATA_FIELDS) {
			putIfPresent(metadata, field, text(row, field));
		}
		putIfPresent(metadata, "bidNtceDtlUrl", source);
		putIfPresent(metadata, "stdNtceDocUrl", safeSource(text(row, "stdNtceDocUrl")));
		for (int index = 1; index <= 10; index++) {
			String url = safeSource(text(row, "ntceSpecDocUrl" + index));
			if (url != null) {
				String fileName = text(row, "ntceSpecFileNm" + index);
				if (fileName == null) {
					fileName = text(row, "ntceSpecDocFileNm" + index);
				}
				putIfPresent(metadata, "ntceSpecFileNm" + index, fileName);
				metadata.put("ntceSpecDocUrl" + index, url);
			}
		}
		return new G2bNoticeSnapshot(text(row, "bidNtceNo"), route.procurementRoute, officialRevision, title, kind,
				text(row, "ntceInsttNm"), text(row, "dminsttNm"), time(text(row, "bidNtceDt")), deadline,
				source, mapper.writeValueAsString(metadata), status);
	}

	private Notice.Status status(String kind, Instant deadline) {
		if (kind != null && kind.contains("취소")) {
			return Notice.Status.ENDED;
		}
		if (deadline == null) {
			return Notice.Status.UNKNOWN;
		}
		return deadline.isAfter(policy.statusReferenceTime(clock.instant()))
				? Notice.Status.ACTIVE
				: Notice.Status.ENDED;
	}

	static String safeSource(String value) {
		if (value == null) {
			return null;
		}
		try {
			URI uri = URI.create(value);
			String host = uri.getHost();
			if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
					|| (uri.getPort() != -1 && uri.getPort() != 443)) {
				return null;
			}
			host = host.toLowerCase(Locale.ROOT);
			if (!(host.equals("g2b.go.kr") || host.endsWith(".g2b.go.kr"))) {
				return null;
			}
			String query = uri.getQuery();
			if (query != null) {
				String lower = query.toLowerCase(Locale.ROOT);
				if (lower.contains("servicekey=") || lower.contains("access_token=") || lower.contains("apikey=")) {
					return null;
				}
			}
			return uri.toASCIIString();
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	private static Instant time(String value) {
		if (value == null) {
			return null;
		}
		String iso = value.replace(' ', 'T');
		try {
			return OffsetDateTime.parse(iso).toInstant();
		} catch (DateTimeParseException exception) {
			for (DateTimeFormatter format : LOCAL_TIME_FORMATS) {
				try {
					return LocalDateTime.parse(iso, format).atZone(KOREA).toInstant();
				} catch (DateTimeParseException ignored) {
					// Try the remaining time formats used by G2B.
				}
			}
			return null;
		}
	}

	static int revision(String value) {
		if (value == null || !REVISION.matcher(value).matches()) {
			throw failure(Reason.INVALID_RESPONSE);
		}
		return Integer.parseInt(value);
	}

	private static void putIfPresent(ObjectNode target, String field, String value) {
		if (value != null) {
			target.put(field, value);
		}
	}

	static String text(JsonNode node, String field) {
		String value = node.path(field).asString("").strip();
		return value.isEmpty() ? null : value;
	}

	static String encode(String text) {
		return URLEncoder.encode(text, StandardCharsets.UTF_8);
	}

	private static G2bLookupException failure(Reason reason) {
		return new G2bLookupException(reason);
	}

	private static Transport jdkTransport() {
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(3))
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		return uri -> {
			HttpRequest request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT)
					.header("Accept", "application/json").GET().build();
			CompletableFuture<HttpResponse<String>> pending =
					client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			try {
				HttpResponse<String> response = pending.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
				return new ApiResponse(response.statusCode(), response.body());
			} catch (InterruptedException exception) {
				pending.cancel(true);
				Thread.currentThread().interrupt();
				throw failure(Reason.UPSTREAM_UNAVAILABLE);
			} catch (ExecutionException | TimeoutException exception) {
				pending.cancel(true);
				// Transport exceptions can contain the authenticated request URL.
				throw failure(Reason.UPSTREAM_UNAVAILABLE);
			}
		};
	}

	@FunctionalInterface
	interface Transport {
		ApiResponse get(URI uri);
	}

	record ApiResponse(int statusCode, String payload) {
	}

	private enum NoticeRoute {
		SERVICE(Notice.ProcurementRoute.SERVICE, "getBidPblancListInfoServc02"),
		GOODS(Notice.ProcurementRoute.GOODS, "getBidPblancListInfoThng02"),
		WORKS(Notice.ProcurementRoute.WORKS, "getBidPblancListInfoCnstwk02"),
		FOREIGN(Notice.ProcurementRoute.FOREIGN, "getBidPblancListInfoFrgcpt02");

		private final Notice.ProcurementRoute procurementRoute;
		private final String operation;

		NoticeRoute(Notice.ProcurementRoute procurementRoute, String operation) {
			this.procurementRoute = procurementRoute;
			this.operation = operation;
		}

		private static NoticeRoute forProcurementRoute(Notice.ProcurementRoute route) {
			for (NoticeRoute candidate : values()) {
				if (candidate.procurementRoute == route) {
					return candidate;
				}
			}
			throw new IllegalArgumentException("Unsupported procurement route: " + route);
		}
	}
}
