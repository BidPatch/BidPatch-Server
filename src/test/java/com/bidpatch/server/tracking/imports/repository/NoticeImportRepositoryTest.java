package com.bidpatch.server.tracking.imports.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.tracking.imports.domain.NoticeImport;
import com.bidpatch.server.tracking.imports.domain.NoticeImport.Status;
import com.bidpatch.server.tracking.imports.domain.NoticeImportItem;
import com.bidpatch.server.user.domain.User;
import com.bidpatch.server.user.repository.RedisTokenRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
@MockitoBean(types = {RedisTokenRepository.class, G2bNoticeClient.class})
class NoticeImportRepositoryTest {

	private static final Instant CUTOFF = Instant.parse("2026-12-15T00:00:00Z");

	@PersistenceContext
	private EntityManager entityManager;

	@Autowired
	private NoticeImportRepository noticeImportRepository;

	@Autowired
	private NoticeImportItemRepository noticeImportItemRepository;

	@Test
	void claimsQueuedAndStrictlyStaleJobsInIdOrderAndLocksTheSelectedJob() {
		Long userId = createUser();
		Long queued = createImport(userId, "queued", Status.QUEUED, CUTOFF.plusSeconds(1)).getId();
		Long active = createImport(userId, "active", Status.RUNNING, CUTOFF.plusSeconds(1)).getId();
		Long boundary = createImport(userId, "boundary", Status.RUNNING, CUTOFF).getId();
		Long stale = createImport(userId, "stale", Status.RUNNING, CUTOFF.minusSeconds(1)).getId();
		Long finished = createImport(userId, "done", Status.COMPLETED, CUTOFF.minusSeconds(1)).getId();
		entityManager.flush();
		entityManager.clear();

		List<Long> ids = noticeImportRepository.findClaimableIds(
				Status.QUEUED, Status.RUNNING, CUTOFF, Pageable.unpaged());
		assertThat(ids).containsSubsequence(queued, stale).doesNotContain(active, boundary, finished);
		NoticeImport locked = noticeImportRepository.findByIdForUpdate(stale).orElseThrow();
		assertThat(locked.getId()).isEqualTo(stale);
		assertThat(entityManager.getLockMode(locked)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
	}

	@Test
	void scopesKeysAndResultsToTheOwnerAndReturnsOnlyTheRequestedItemsInPositionOrder() {
		Long ownerId = createUser();
		Long otherId = createUser();
		NoticeImport first = createImport(ownerId, "same-key", Status.QUEUED, CUTOFF);
		NoticeImport other = createImport(otherId, "same-key", Status.QUEUED, CUTOFF);
		noticeImportItemRepository.saveAll(List.of(
				new NoticeImportItem(first, 1, "R26BK00000002", "002", null, null, null),
				new NoticeImportItem(other, 0, "R26BK00000003", null, null, null, null),
				new NoticeImportItem(first, 0, "R26BK00000001", "001", null, null, null)));
		entityManager.flush();
		entityManager.clear();

		assertThat(noticeImportRepository.findByUserIdAndIdempotencyKey(ownerId, "same-key"))
				.map(NoticeImport::getId).contains(first.getId());
		assertThat(noticeImportRepository.findByUserIdAndIdempotencyKey(otherId, "same-key"))
				.map(NoticeImport::getId).contains(other.getId());
		assertThat(noticeImportRepository.findByIdAndUserId(first.getId(), ownerId)).isPresent();
		assertThat(noticeImportRepository.findByIdAndUserId(first.getId(), otherId)).isEmpty();
		assertThat(noticeImportItemRepository.findByNoticeImport_IdOrderByPositionAsc(first.getId()))
				.extracting(NoticeImportItem::getNoticeNumber).containsExactly("R26BK00000001", "R26BK00000002");
	}

	private Long createUser() {
		User user = new User("가져오기 테스트", UUID.randomUUID() + "@example.com", "test-hash");
		entityManager.persist(user);
		return user.getId();
	}

	private NoticeImport createImport(Long userId, String key, Status status, Instant updatedAt) {
		return noticeImportRepository.save(new NoticeImport(
				userId, status, key, "fingerprint", null, CUTOFF.minusSeconds(60), updatedAt));
	}
}
