package com.bidpatch.server.notification.repository;

import com.bidpatch.server.notification.domain.Notification;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

	@Query("""
			select n
			from Notification n
			where n.userId = :userId
			  and (:unreadOnly = false or n.readAt is null)
			  and (:cursor is null or n.id < :cursor)
			order by n.id desc
			""")
	List<Notification> findPageByUserId(
			@Param("userId") Long userId,
			@Param("unreadOnly") boolean unreadOnly,
			@Param("cursor") Long cursor,
			Pageable pageable
	);

	long countByUserIdAndReadAtIsNull(Long userId);

	@Query("select max(n.id) from Notification n where n.userId = :userId")
	Optional<Long> findLatestIdByUserId(@Param("userId") Long userId);

	Optional<Notification> findByIdAndUserId(Long id, Long userId);

	boolean existsByDedupKey(String dedupKey);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("update Notification n set n.readAt = :readAt where n.userId = :userId and n.readAt is null")
	int markAllReadByUserId(@Param("userId") Long userId, @Param("readAt") Instant readAt);
}
