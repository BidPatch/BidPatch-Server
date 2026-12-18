package com.bidpatch.server.submission.completion.repository;

import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SubmissionMarkRepository extends JpaRepository<SubmissionMark, SubmissionMarkId> {

	List<SubmissionMark> findByIdTrackedNoticeIdAndIdOfficialRevision(
			Long trackedNoticeId,
			String officialRevision
	);
}
