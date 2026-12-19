package com.bidpatch.server.notification.deadline;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DeadlineReminderRepository extends JpaRepository<DeadlineReminder, Long> {

	List<DeadlineReminder> findByNotificationId(Long notificationId);

	@Query("""
			select reminder.dueAt from DeadlineReminder reminder
			where reminder.trackedNoticeId = :trackedNoticeId and reminder.officialRevision = :officialRevision
			""")
	List<Instant> findDueAts(
			@Param("trackedNoticeId") Long trackedNoticeId,
			@Param("officialRevision") String officialRevision
	);
}
