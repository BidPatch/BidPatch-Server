package com.bidpatch.server.mail.outbox;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EmailOutboxRepository extends JpaRepository<EmailOutbox, Long> {

	boolean existsByDedupKey(String dedupKey);

	/**
	 * 보낼 차례가 된 행을 잠근다. {@code SKIP LOCKED}로 다른 워커가 잡은 행은 건너뛰므로
	 * 서버가 여러 대여도 같은 메일을 동시에 잡지 않는다. 점유가 만료된 {@code SENDING} 행도 다시 잡는다.
	 */
	@Query(value = "select * from email_outbox"
			+ " where (status = 'PENDING' and next_attempt_at <= :now)"
			+ " or (status = 'SENDING' and locked_until < :now)"
			+ " order by next_attempt_at asc, id asc"
			+ " limit :limit for update skip locked", nativeQuery = true)
	List<EmailOutbox> lockDue(@Param("now") Instant now, @Param("limit") int limit);

	@Modifying
	@Query("delete from EmailOutbox outbox where outbox.status in :statuses and outbox.updatedAt < :before")
	int deleteFinishedBefore(@Param("statuses") List<EmailOutbox.Status> statuses, @Param("before") Instant before);
}
