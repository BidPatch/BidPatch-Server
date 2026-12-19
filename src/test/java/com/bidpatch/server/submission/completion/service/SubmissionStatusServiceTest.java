package com.bidpatch.server.submission.completion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bidpatch.server.notice.checklist.domain.Checklist;
import com.bidpatch.server.notice.checklist.domain.SubmissionUnit;
import com.bidpatch.server.notice.checklist.domain.UnitCode;
import com.bidpatch.server.notice.checklist.repository.ChecklistRepository;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeEvidence;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.shared.exception.ApplicationException;
import com.bidpatch.server.submission.completion.domain.SubmissionMark;
import com.bidpatch.server.submission.completion.domain.SubmissionMarkId;
import com.bidpatch.server.submission.completion.dto.SubmissionMarkSource;
import com.bidpatch.server.submission.completion.dto.SubmissionStatusesResponse;
import com.bidpatch.server.submission.completion.dto.UpdateSubmissionStatusResponse;
import com.bidpatch.server.submission.completion.repository.SubmissionMarkRepository;
import com.bidpatch.server.tracking.domain.TrackedNotice;
import com.bidpatch.server.tracking.repository.OwnedTrackedNotice;
import com.bidpatch.server.tracking.repository.TrackedNoticeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

class SubmissionStatusServiceTest {

	private static final Instant NOW_WITH_NANOS = Instant.parse("2026-12-18T05:00:00.123456789Z");
	private static final Instant NOW_MICROS = Instant.parse("2026-12-18T05:00:00.123456Z");
	private static final Instant EARLIER = Instant.parse("2026-12-17T01:30:00Z");

	private final TrackedNoticeRepository trackedNoticeRepository = mock(TrackedNoticeRepository.class);
	private final NoticeRepository noticeRepository = mock(NoticeRepository.class);
	private final NoticeVersionRepository noticeVersionRepository = mock(NoticeVersionRepository.class);
	private final ChecklistRepository checklistRepository = mock(ChecklistRepository.class);
	private final SubmissionMarkRepository submissionMarkRepository = mock(SubmissionMarkRepository.class);

	private SubmissionStatusService service;
	private Notice notice;
	private TrackedNotice tracked;
	private NoticeVersion version1;
	private List<SubmissionUnit> units;

	@BeforeEach
	void setUp() {
		service = new SubmissionStatusService(
				trackedNoticeRepository,
				noticeRepository,
				noticeVersionRepository,
				checklistRepository,
				submissionMarkRepository,
				Clock.fixed(NOW_WITH_NANOS, ZoneOffset.UTC)
		);

		notice = new Notice(
				"R26BK01899089",
				Notice.ProcurementRoute.SERVICE,
				Notice.Status.ACTIVE,
				EARLIER,
				Notice.CollectionStatus.READY,
				null,
				null
		);
		ReflectionTestUtils.setField(notice, "id", 10L);
		tracked = new TrackedNotice(1L, 10L, EARLIER, null);
		ReflectionTestUtils.setField(tracked, "id", 100L);
		version1 = newVersion(200L, 1, "000");

		List<NoticeEvidence> evidence = List.of(
				new NoticeEvidence(200L, null, "공고문 제출 안내", "공동수급협정서 및 가격입찰서 제출"));
		units = List.of(
				new SubmissionUnit(UnitCode.JOINT_AGREEMENT, "공동수급협정서", "공동수급으로 참여하는 경우", evidence),
				new SubmissionUnit(UnitCode.PRICE_BID, "가격입찰서", null, evidence)
		);
	}

	@Test
	void getSubmissionStatusesReturnsNullsAndEmptyItemsWhenNoVersionExists() {
		when(trackedNoticeRepository.findOwnedActiveById(1L, 100L))
				.thenReturn(Optional.of(new OwnedTrackedNotice(tracked, notice)));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L))
				.thenReturn(Optional.empty());

		SubmissionStatusesResponse response = service.getSubmissionStatuses(1L, 100L, null);

		assertThat(response.noticeVersionId()).isNull();
		assertThat(response.officialRevision()).isNull();
		assertThat(response.checklistStatus()).isNull();
		assertThat(response.items()).isEmpty();
	}

	@Test
	void getSubmissionStatusesReturnsEmptyItemsWhenOfficialRevisionMissingOrChecklistNotReady() {
		NoticeVersion noRevisionVersion = newVersion(201L, 1, null);
		Checklist readyChecklist = readyChecklist(noRevisionVersion, units);
		when(trackedNoticeRepository.findOwnedActiveById(1L, 100L))
				.thenReturn(Optional.of(new OwnedTrackedNotice(tracked, notice)));
		when(noticeVersionRepository.findByIdAndNotice_Id(201L, 10L))
				.thenReturn(Optional.of(noRevisionVersion));
		when(checklistRepository.findByNoticeVersion_Id(201L))
				.thenReturn(Optional.of(readyChecklist));

		SubmissionStatusesResponse noRevResponse = service.getSubmissionStatuses(1L, 100L, 201L);
		assertThat(noRevResponse.noticeVersionId()).isEqualTo("201");
		assertThat(noRevResponse.officialRevision()).isNull();
		assertThat(noRevResponse.checklistStatus()).isEqualTo(Checklist.Status.READY);
		assertThat(noRevResponse.items()).isEmpty();

		when(noticeVersionRepository.findByIdAndNotice_Id(200L, 10L))
				.thenReturn(Optional.of(version1));
		when(checklistRepository.findByNoticeVersion_Id(200L))
				.thenReturn(Optional.of(Checklist.queued(version1, EARLIER)));

		SubmissionStatusesResponse queuedResponse = service.getSubmissionStatuses(1L, 100L, 200L);
		assertThat(queuedResponse.noticeVersionId()).isEqualTo("200");
		assertThat(queuedResponse.officialRevision()).isEqualTo("000");
		assertThat(queuedResponse.checklistStatus()).isEqualTo(Checklist.Status.QUEUED);
		assertThat(queuedResponse.items()).isEmpty();
	}

	@Test
	void getSubmissionStatusesPreservesChecklistUnitOrderAndMapsMarks() {
		Checklist readyChecklist = readyChecklist(version1, units);
		SubmissionMark jointMark = new SubmissionMark(
				new SubmissionMarkId(100L, "000", UnitCode.JOINT_AGREEMENT.name()),
				EARLIER
		);

		when(trackedNoticeRepository.findOwnedActiveById(1L, 100L))
				.thenReturn(Optional.of(new OwnedTrackedNotice(tracked, notice)));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L))
				.thenReturn(Optional.of(version1));
		when(checklistRepository.findByNoticeVersion_Id(200L))
				.thenReturn(Optional.of(readyChecklist));
		when(submissionMarkRepository.findByIdTrackedNoticeIdAndIdOfficialRevision(100L, "000"))
				.thenReturn(List.of(jointMark));

		SubmissionStatusesResponse response = service.getSubmissionStatuses(1L, 100L, null);

		assertThat(response.noticeVersionId()).isEqualTo("200");
		assertThat(response.officialRevision()).isEqualTo("000");
		assertThat(response.checklistStatus()).isEqualTo(Checklist.Status.READY);
		assertThat(response.items()).hasSize(2);
		assertThat(response.items().get(0).unitCode()).isEqualTo(UnitCode.JOINT_AGREEMENT);
		assertThat(response.items().get(0).label()).isEqualTo("공동수급협정서");
		assertThat(response.items().get(0).applicability()).isEqualTo("공동수급으로 참여하는 경우");
		assertThat(response.items().get(0).markedSubmitted()).isTrue();
		assertThat(response.items().get(0).markSource()).isEqualTo(SubmissionMarkSource.USER_REPORTED);
		assertThat(response.items().get(0).markedAt()).isEqualTo(EARLIER);

		assertThat(response.items().get(1).unitCode()).isEqualTo(UnitCode.PRICE_BID);
		assertThat(response.items().get(1).applicability()).isNull();
		assertThat(response.items().get(1).markedSubmitted()).isFalse();
		assertThat(response.items().get(1).markSource()).isNull();
		assertThat(response.items().get(1).markedAt()).isNull();
	}

	@Test
	void requireLatestBlocksBothMarkingAndClearingAfterSameRevisionReplacement() {
		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(100L, 1L))
				.thenReturn(Optional.of(tracked));
		when(noticeRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(notice));
		when(noticeVersionRepository.findByIdAndNotice_Id(200L, 10L)).thenReturn(Optional.of(version1));
		when(noticeVersionRepository.findFirstByNotice_IdOrderByVersionNumberDesc(10L))
				.thenReturn(Optional.of(newVersion(201L, 2, "000")));

		for (boolean submitted : List.of(true, false)) {
			assertThatThrownBy(() -> service.updateSubmissionStatus(1L, 100L, "PRICE_BID", "200", submitted, true))
					.isInstanceOfSatisfying(ApplicationException.class, error -> {
						assertThat(error.getStatus()).isEqualTo(HttpStatus.CONFLICT);
						assertThat(error.getCode()).isEqualTo("SUBMISSION_CHANGED");
					});
		}
		verify(submissionMarkRepository, never()).save(any());
		verify(submissionMarkRepository, never()).delete(any());
	}

	@Test
	void updateSubmissionStatusCreatesMarkTruncatedToMicrosAndIsIdempotentOnRepeatTrue() {
		Checklist readyChecklist = readyChecklist(version1, units);
		SubmissionMarkId markId = new SubmissionMarkId(100L, "000", UnitCode.PRICE_BID.name());

		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(100L, 1L))
				.thenReturn(Optional.of(tracked));
		when(noticeVersionRepository.findByIdAndNotice_Id(200L, 10L))
				.thenReturn(Optional.of(version1));
		when(checklistRepository.findByNoticeVersion_Id(200L))
				.thenReturn(Optional.of(readyChecklist));
		when(submissionMarkRepository.findById(markId)).thenReturn(Optional.empty());
		when(submissionMarkRepository.save(any(SubmissionMark.class)))
				.thenAnswer(invocation -> invocation.getArgument(0));

		UpdateSubmissionStatusResponse created = service.updateSubmissionStatus(
				1L, 100L, "PRICE_BID", "200", true);

		ArgumentCaptor<SubmissionMark> captor = ArgumentCaptor.forClass(SubmissionMark.class);
		verify(submissionMarkRepository).save(captor.capture());
		assertThat(captor.getValue().getId()).isEqualTo(markId);
		assertThat(captor.getValue().getMarkedAt()).isEqualTo(NOW_MICROS);
		assertThat(created.noticeVersionId()).isEqualTo("200");
		assertThat(created.officialRevision()).isEqualTo("000");
		assertThat(created.item().markedSubmitted()).isTrue();
		assertThat(created.item().markSource()).isEqualTo(SubmissionMarkSource.USER_REPORTED);
		assertThat(created.item().markedAt()).isEqualTo(NOW_MICROS);

		SubmissionMark existing = new SubmissionMark(markId, EARLIER);
		when(submissionMarkRepository.findById(markId)).thenReturn(Optional.of(existing));

		UpdateSubmissionStatusResponse repeated = service.updateSubmissionStatus(
				1L, 100L, "PRICE_BID", "200", true);
		assertThat(repeated.item().markedAt()).isEqualTo(EARLIER);
		verify(submissionMarkRepository).save(any(SubmissionMark.class));
	}

	@Test
	void updateSubmissionStatusDeletesExistingMarkAndSucceedsWhenAlreadyUnmarked() {
		Checklist readyChecklist = readyChecklist(version1, units);
		SubmissionMarkId markId = new SubmissionMarkId(100L, "000", UnitCode.JOINT_AGREEMENT.name());
		SubmissionMark existing = new SubmissionMark(markId, EARLIER);

		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(100L, 1L))
				.thenReturn(Optional.of(tracked));
		when(noticeVersionRepository.findByIdAndNotice_Id(200L, 10L))
				.thenReturn(Optional.of(version1));
		when(checklistRepository.findByNoticeVersion_Id(200L))
				.thenReturn(Optional.of(readyChecklist));
		when(submissionMarkRepository.findById(markId)).thenReturn(Optional.of(existing));

		UpdateSubmissionStatusResponse cleared = service.updateSubmissionStatus(
				1L, 100L, "JOINT_AGREEMENT", "200", false);

		verify(submissionMarkRepository).delete(existing);
		assertThat(cleared.item().markedSubmitted()).isFalse();
		assertThat(cleared.item().markSource()).isNull();
		assertThat(cleared.item().markedAt()).isNull();

		when(submissionMarkRepository.findById(markId)).thenReturn(Optional.empty());
		UpdateSubmissionStatusResponse clearedAgain = service.updateSubmissionStatus(
				1L, 100L, "JOINT_AGREEMENT", "200", false);
		assertThat(clearedAgain.item().markedSubmitted()).isFalse();
		verify(submissionMarkRepository, never()).save(any());
	}

	@Test
	void updateSubmissionStatusRejectsMissingRevisionUnreadyChecklistAndAbsentUnitCode() {
		when(trackedNoticeRepository.findByIdAndUserIdAndUntrackedAtIsNullForUpdate(100L, 1L))
				.thenReturn(Optional.of(tracked));

		NoticeVersion noRevision = newVersion(201L, 1, " ");
		when(noticeVersionRepository.findByIdAndNotice_Id(201L, 10L))
				.thenReturn(Optional.of(noRevision));
		assertThatThrownBy(() -> service.updateSubmissionStatus(1L, 100L, "PRICE_BID", "201", true))
				.isInstanceOf(ApplicationException.class)
				.satisfies(error -> {
					ApplicationException ex = (ApplicationException) error;
					assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
					assertThat(ex.getCode()).isEqualTo("OFFICIAL_REVISION_REQUIRED");
				});

		when(noticeVersionRepository.findByIdAndNotice_Id(200L, 10L))
				.thenReturn(Optional.of(version1));
		when(checklistRepository.findByNoticeVersion_Id(200L))
				.thenReturn(Optional.of(Checklist.queued(version1, EARLIER)));
		assertThatThrownBy(() -> service.updateSubmissionStatus(1L, 100L, "PRICE_BID", "200", true))
				.isInstanceOf(ApplicationException.class)
				.satisfies(error -> {
					ApplicationException ex = (ApplicationException) error;
					assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
					assertThat(ex.getCode()).isEqualTo("CHECKLIST_NOT_READY");
				});

		when(checklistRepository.findByNoticeVersion_Id(200L))
				.thenReturn(Optional.of(readyChecklist(version1, units)));
		for (String missingUnit : List.of("PROPOSAL", "price_bid", "UNKNOWN_UNIT")) {
			assertThatThrownBy(() -> service.updateSubmissionStatus(1L, 100L, missingUnit, "200", true))
					.isInstanceOf(ApplicationException.class)
					.satisfies(error -> {
						ApplicationException ex = (ApplicationException) error;
						assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
						assertThat(ex.getCode()).isEqualTo("RESOURCE_NOT_FOUND");
					});
		}
	}

	@Test
	void rejectsInvalidInputsBeforeDatabaseLookup() {
		assertThatThrownBy(() -> service.getSubmissionStatuses(1L, 0L, null))
				.isInstanceOf(ApplicationException.class)
				.extracting(error -> ((ApplicationException) error).getCode())
				.isEqualTo("INVALID_REQUEST");

		assertThatThrownBy(() -> service.getSubmissionStatuses(1L, 100L, -1L))
				.isInstanceOf(ApplicationException.class)
				.extracting(error -> ((ApplicationException) error).getCode())
				.isEqualTo("INVALID_REQUEST");

		for (String badVersionId : List.of("", "0", "01", "-5", "abc", "9999999999999999999")) {
			assertThatThrownBy(() -> service.updateSubmissionStatus(1L, 100L, "PRICE_BID", badVersionId, true))
					.isInstanceOf(ApplicationException.class)
					.extracting(error -> ((ApplicationException) error).getCode())
					.isEqualTo("INVALID_REQUEST");
		}

		assertThatThrownBy(() -> service.updateSubmissionStatus(1L, 100L, " ", "200", true))
				.isInstanceOf(ApplicationException.class)
				.extracting(error -> ((ApplicationException) error).getCode())
				.isEqualTo("INVALID_REQUEST");

		assertThatThrownBy(() -> service.updateSubmissionStatus(1L, 100L, "PRICE_BID", "200", null))
				.isInstanceOf(ApplicationException.class)
				.extracting(error -> ((ApplicationException) error).getCode())
				.isEqualTo("INVALID_REQUEST");

		verify(trackedNoticeRepository, never()).findOwnedActiveById(any(), any());
		verify(trackedNoticeRepository, never()).findByIdAndUserIdAndUntrackedAtIsNullForUpdate(any(), any());
	}

	private NoticeVersion newVersion(Long id, int number, String officialRevision) {
		NoticeVersion version = new NoticeVersion(
				notice,
				number,
				officialRevision,
				"일반용역",
				"테스트 공고",
				"발주기관",
				"수요기관",
				EARLIER,
				EARLIER.plusSeconds(86400),
				"https://example.test/notice",
				"g2b/ref-" + number,
				"meta-" + number,
				"snap-" + number,
				EARLIER
		);
		ReflectionTestUtils.setField(version, "id", id);
		return version;
	}

	private Checklist readyChecklist(NoticeVersion version, List<SubmissionUnit> submissionUnits) {
		Checklist checklist = Checklist.queued(version, EARLIER);
		ReflectionTestUtils.setField(checklist, "id", 300L + version.getVersionNumber());
		checklist.markReady(submissionUnits, EARLIER);
		return checklist;
	}
}
