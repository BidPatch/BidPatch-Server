package com.bidpatch.server.tracking.imports.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.tracking.imports.dto.NoticeImportCandidateRequest;
import com.bidpatch.server.tracking.imports.repository.NoticeImportItemRepository;
import com.bidpatch.server.tracking.imports.repository.NoticeImportRepository;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.UserRepository;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class NoticeImportServiceTest {

	private final NoticeImportRepository imports = mock(NoticeImportRepository.class);
	private final NoticeImportItemRepository items = mock(NoticeImportItemRepository.class);
	private final UserRepository userRepository = mock(UserRepository.class);
	private final G2bNoticeClient client = mock(G2bNoticeClient.class);
	private final NoticeImportService service = new NoticeImportService(imports, items, userRepository, client);

	@Test
	void idempotentStartReturnsAnExistingJobAndRejectsDifferentCandidates() {
		when(userRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(mock(User.class)));
		when(client.isConfigured()).thenReturn(true);
		when(imports.findByUserIdAndIdempotencyKey(2L, "request-key")).thenReturn(Optional.empty());
		ArgumentCaptor<NoticeImport> created = ArgumentCaptor.forClass(NoticeImport.class);
		doAnswer(call -> {
			NoticeImport job = call.getArgument(0);
			ReflectionTestUtils.setField(job, "id", 401L);
			return job;
		}).when(imports).save(any(NoticeImport.class));
		List<NoticeImportCandidateRequest> candidates = List.of(new NoticeImportCandidateRequest("R26BK01503660", "001"));
		assertThat(service.createNoticeImport(2L, "request-key", candidates).importId()).isEqualTo("401");
		verify(imports).save(created.capture());
		when(imports.findByUserIdAndIdempotencyKey(2L, "request-key")).thenReturn(Optional.of(created.getValue()));
		assertThat(service.createNoticeImport(2L, "request-key", candidates).importId()).isEqualTo("401");
		assertThatThrownBy(() -> service.createNoticeImport(2L, "request-key",
				List.of(new NoticeImportCandidateRequest("R26BK01503660", "002"))))
				.isInstanceOf(ApplicationException.class)
				.extracting("code").isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
		verify(imports).save(any(NoticeImport.class));
	}

	private static List<String> invalidIdempotencyKeys() {
		return Arrays.asList(null, "", "key with space", "key\n", "키", "a".repeat(256));
	}

	@ParameterizedTest
	@MethodSource("invalidIdempotencyKeys")
	void rejectsInvalidIdempotencyKeysBeforeAccessingStorage(String key) {
		assertThatThrownBy(() -> service.createNoticeImport(2L, key,
				List.of(new NoticeImportCandidateRequest("R1", null))))
				.isInstanceOf(ApplicationException.class)
				.extracting("code").isEqualTo("INVALID_REQUEST");
		verifyNoInteractions(imports, items, userRepository, client);
	}

	private static Stream<List<NoticeImportCandidateRequest>> invalidCandidates() {
		return Stream.of(
				null,
				List.of(),
				Collections.singletonList(null),
				List.of(new NoticeImportCandidateRequest(null, null)),
				List.of(new NoticeImportCandidateRequest("", null)),
				List.of(new NoticeImportCandidateRequest("invalid number", null)),
				List.of(new NoticeImportCandidateRequest("a".repeat(65), null)),
				List.of(new NoticeImportCandidateRequest("R1", "")),
				List.of(new NoticeImportCandidateRequest("R1", "1234")),
				List.of(new NoticeImportCandidateRequest("R1", "A")),
				Collections.nCopies(101, new NoticeImportCandidateRequest("R1", null)));
	}

	@ParameterizedTest
	@MethodSource("invalidCandidates")
	void rejectsInvalidCandidatesBeforeAccessingStorage(List<NoticeImportCandidateRequest> candidates) {
		assertThatThrownBy(() -> service.createNoticeImport(2L, "request-key", candidates))
				.isInstanceOf(ApplicationException.class)
				.extracting("code").isEqualTo("INVALID_REQUEST");
		verifyNoInteractions(imports, items, userRepository, client);
	}

	@Test
	void normalizesNumbersAndPreservesRevisionAndRequestOrder() {
		when(userRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(mock(User.class)));
		when(client.isConfigured()).thenReturn(true);
		when(imports.save(any(NoticeImport.class))).thenAnswer(call -> {
			NoticeImport job = call.getArgument(0);
			ReflectionTestUtils.setField(job, "id", 123L);
			return job;
		});
		service.createNoticeImport(2L, "key", List.of(
				new NoticeImportCandidateRequest("r-a", "001"),
				new NoticeImportCandidateRequest("r-b", null)));
		ArgumentCaptor<List<NoticeImportItem>> rows = ArgumentCaptor.captor();
		verify(items).saveAll(rows.capture());
		assertThat(rows.getValue()).extracting(NoticeImportItem::getPosition).containsExactly(0, 1);
		assertThat(rows.getValue()).extracting(NoticeImportItem::getNoticeNumber).containsExactly("R-A", "R-B");
		assertThat(rows.getValue()).extracting(NoticeImportItem::getObservedRevision).containsExactly("001", null);
	}

	@Test
	void cannotReadAnotherUsersImport() {
		when(imports.findByIdAndUserId(42L, 23L)).thenReturn(Optional.empty());
		assertThatThrownBy(() -> service.getNoticeImportResult(23L, 42L))
				.isInstanceOf(ApplicationException.class)
				.extracting("code").isEqualTo("RESOURCE_NOT_FOUND");
		verifyNoInteractions(items);
	}

	@Test
	void doesNotExposeUnfinishedRows() {
		NoticeImport job = new NoticeImport(2L, NoticeImport.Status.QUEUED, "key", "fingerprint", null,
				Instant.EPOCH, Instant.EPOCH);
		ReflectionTestUtils.setField(job, "id", 42L);
		when(imports.findByIdAndUserId(42L, 2L)).thenReturn(Optional.of(job));
		assertThat(service.getNoticeImportResult(2L, 42L).items()).isNull();
		job.claim("token", Instant.now());
		assertThat(service.getNoticeImportResult(2L, 42L).items()).isNull();
		verifyNoInteractions(items);
	}
}
