package com.bidpatch.server.notice.change.service;

import com.bidpatch.server.notice.checklist.service.ChecklistAnalysisService;
import com.bidpatch.server.notice.domain.Notice;
import com.bidpatch.server.notice.exception.G2bLookupException;
import com.bidpatch.server.notice.exception.NoticeCollectionException;
import com.bidpatch.server.notice.g2b.G2bNoticeClient;
import com.bidpatch.server.notice.g2b.G2bNoticeSnapshot;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector.CollectedOriginals;
import com.bidpatch.server.notice.g2b.NoticeOriginalCollector;
import com.bidpatch.server.notice.repository.NoticeRepository;
import com.bidpatch.server.notice.version.domain.NoticeAttachment;
import com.bidpatch.server.notice.version.domain.NoticeVersion;
import com.bidpatch.server.notice.version.repository.NoticeAttachmentRepository;
import com.bidpatch.server.notice.version.repository.NoticeVersionRepository;
import com.bidpatch.server.notification.service.NotificationDispatchService;
import com.bidpatch.server.shared.domain.FailureDetails;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class NoticeRevisionMonitorService {

	private static final Logger log = LoggerFactory.getLogger(NoticeRevisionMonitorService.class);

	static final Duration CONTENT_REVERIFY_INTERVAL = Duration.ofDays(7);
	static final Duration URGENT_CONTENT_REVERIFY_INTERVAL = Duration.ofHours(24);
	static final Duration URGENT_DEADLINE_WINDOW = Duration.ofHours(24);
	static final List<Notice.Status> MONITORABLE_STATUSES = List.of(
			Notice.Status.ACTIVE,
			Notice.Status.UNKNOWN
	);

	private final NoticeRepository noticeRepository;
	private final NoticeVersionRepository noticeVersionRepository;
	private final NoticeAttachmentRepository noticeAttachmentRepository;
	private final G2bNoticeClient g2bNoticeClient;
	private final NoticeOriginalCollector noticeOriginalCollector;
	private final ChecklistAnalysisService checklistAnalysisService;
	private final RevisionAnalysisService revisionAnalysisService;
	private final NotificationDispatchService notificationDispatchService;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;
	private final boolean enabled;

	@Autowired
	public NoticeRevisionMonitorService(
			NoticeRepository noticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			NoticeAttachmentRepository noticeAttachmentRepository,
			G2bNoticeClient g2bNoticeClient,
			NoticeOriginalCollector noticeOriginalCollector,
			ChecklistAnalysisService checklistAnalysisService,
			RevisionAnalysisService revisionAnalysisService,
			NotificationDispatchService notificationDispatchService,
			PlatformTransactionManager transactionManager,
			@Value("${bidpatch.revision-monitor.enabled:true}") boolean enabled
	) {
		this(
				noticeRepository,
				noticeVersionRepository,
				noticeAttachmentRepository,
				g2bNoticeClient,
				noticeOriginalCollector,
				checklistAnalysisService,
				revisionAnalysisService,
				notificationDispatchService,
				transactionManager,
				Clock.systemUTC(),
				enabled
		);
	}

	NoticeRevisionMonitorService(
			NoticeRepository noticeRepository,
			NoticeVersionRepository noticeVersionRepository,
			NoticeAttachmentRepository noticeAttachmentRepository,
			G2bNoticeClient g2bNoticeClient,
			NoticeOriginalCollector noticeOriginalCollector,
			ChecklistAnalysisService checklistAnalysisService,
			RevisionAnalysisService revisionAnalysisService,
			NotificationDispatchService notificationDispatchService,
			PlatformTransactionManager transactionManager,
			Clock clock,
			boolean enabled
	) {
		this.noticeRepository = noticeRepository;
		this.noticeVersionRepository = noticeVersionRepository;
		this.noticeAttachmentRepository = noticeAttachmentRepository;
		this.g2bNoticeClient = g2bNoticeClient;
		this.noticeOriginalCollector = noticeOriginalCollector;
		this.checklistAnalysisService = checklistAnalysisService;
		this.revisionAnalysisService = revisionAnalysisService;
		this.notificationDispatchService = notificationDispatchService;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.clock = clock;
		this.enabled = enabled;
	}

	@Scheduled(cron = "${bidpatch.revision-monitor.cron:0 0 * * * *}", zone = "Asia/Seoul")
	public void runHourlyCheck() {
		if (!isActive()) {
			return;
		}
		List<Long> noticeIds = noticeRepository.findMonitorableIds(MONITORABLE_STATUSES);
		for (Long noticeId : noticeIds) {
			try {
				checkNotice(noticeId);
			} catch (RuntimeException exception) {
				log.warn("정기 정정공고 확인 중 오류가 발생했습니다 (noticeId={})", noticeId, exception);
			}
		}
	}

	public CheckOutcome checkNotice(Long noticeId) {
		if (!isActive()) {
			return CheckOutcome.DISABLED;
		}
		MonitorSnapshot currentState = transactionTemplate.execute(status -> readState(noticeId));
		if (currentState == null) {
			return CheckOutcome.SKIPPED;
		}

		G2bNoticeSnapshot snapshot;
		try {
			snapshot = g2bNoticeClient.lookupLatest(
					currentState.noticeNumber(),
					currentState.procurementRoute(),
					currentState.officialRevision()
			).orElse(null);
		} catch (G2bLookupException exception) {
			log.warn("조달청 정정 공고 조회에 실패했습니다 (noticeNumber={}, code={})",
					currentState.noticeNumber(), exception.code());
			return CheckOutcome.LOOKUP_FAILED;
		}
		if (snapshot == null) {
			return CheckOutcome.NOT_FOUND;
		}

		Instant now = clock.instant();
		boolean needsDownload = needsOriginalDownload(currentState, snapshot, now);
		if (!needsDownload) {
			return transactionTemplate.execute(status -> updateStatusOnly(noticeId, snapshot, now));
		}

		CollectedOriginals originals;
		try {
			originals = noticeOriginalCollector.collect(snapshot);
		} catch (NoticeCollectionException exception) {
			log.warn("조달청 정정 공고 원본 수집에 실패했습니다 (noticeNumber={}, code={})",
					currentState.noticeNumber(), exception.code());
			if (currentState.latestVersionId() == null) {
				FailureDetails failure = new FailureDetails(
						exception.code(), exception.getMessage(), exception.retryable());
				Boolean markedFailed = transactionTemplate.execute(status -> failInitialCollection(noticeId, failure));
				if (Boolean.TRUE.equals(markedFailed)) {
					notificationDispatchService.notifyCollectionFailed(
							noticeId,
							currentState.noticeNumber(),
							"monitor-" + now.truncatedTo(ChronoUnit.HOURS),
							failure.detail(),
							now
					);
				}
			}
			return CheckOutcome.COLLECTION_FAILED;
		}

		return transactionTemplate.execute(status -> persistCheckedSnapshot(noticeId, snapshot, originals, now));
	}

	private boolean isActive() {
		return enabled && g2bNoticeClient.isConfigured();
	}

	private MonitorSnapshot readState(Long noticeId) {
		Notice notice = noticeRepository.findById(noticeId).orElse(null);
		if (notice == null
				|| notice.getStatus() == Notice.Status.ENDED
				|| notice.getCollectionStatus() == Notice.CollectionStatus.RUNNING) {
			return null;
		}
		NoticeVersion latest = noticeVersionRepository
				.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId())
				.orElse(null);
		return new MonitorSnapshot(
				notice.getId(),
				notice.getNoticeNumber(),
				notice.getProcurementRoute(),
				notice.getLastContentVerifiedAt(),
				latest == null ? null : latest.getId(),
				latest == null ? null : latest.getOfficialRevision(),
				latest == null ? null : latest.getSourceMetadataHash(),
				latest == null ? null : latest.getBidDeadlineAt()
		);
	}

	private boolean needsOriginalDownload(
			MonitorSnapshot currentState,
			G2bNoticeSnapshot snapshot,
			Instant now
	) {
		if (currentState.latestVersionId() == null) {
			return true;
		}
		if (!Objects.equals(currentState.officialRevision(), snapshot.officialRevision())) {
			return true;
		}
		String candidateMetadataHash = NoticeOriginalCollector.metadataHash(snapshot.sourceMetadataJson());
		if (!Objects.equals(currentState.sourceMetadataHash(), candidateMetadataHash)) {
			return true;
		}
		if (currentState.lastContentVerifiedAt() == null) {
			return true;
		}
		Instant deadline = currentState.bidDeadlineAt();
		boolean urgent = deadline != null
				&& deadline.isAfter(now)
				&& !deadline.isAfter(now.plus(URGENT_DEADLINE_WINDOW));
		Duration verifyInterval = urgent ? URGENT_CONTENT_REVERIFY_INTERVAL : CONTENT_REVERIFY_INTERVAL;
		return currentState.lastContentVerifiedAt().isBefore(now.minus(verifyInterval));
	}

	private CheckOutcome updateStatusOnly(Long noticeId, G2bNoticeSnapshot snapshot, Instant now) {
		Notice notice = noticeRepository.findByIdForUpdate(noticeId).orElse(null);
		if (notice == null) {
			return CheckOutcome.SKIPPED;
		}
		notice.updatePublicStatus(snapshot.route(), snapshot.status(), now);
		return snapshot.ended() ? CheckOutcome.MARKED_ENDED : CheckOutcome.NO_CHANGE;
	}

	private boolean failInitialCollection(Long noticeId, FailureDetails failure) {
		Notice notice = noticeRepository.findByIdForUpdate(noticeId).orElse(null);
		if (notice == null || notice.getCollectionStatus() == Notice.CollectionStatus.RUNNING) {
			return false;
		}
		boolean hasVersion = noticeVersionRepository
				.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId())
				.isPresent();
		if (!hasVersion) {
			notice.failCollection(failure);
			return true;
		}
		return false;
	}

	private CheckOutcome persistCheckedSnapshot(
			Long noticeId,
			G2bNoticeSnapshot snapshot,
			CollectedOriginals originals,
			Instant now
	) {
		Notice notice = noticeRepository.findByIdForUpdate(noticeId).orElse(null);
		if (notice == null || notice.getCollectionStatus() == Notice.CollectionStatus.RUNNING) {
			return CheckOutcome.SKIPPED;
		}
		notice.updatePublicStatus(snapshot.route(), snapshot.status(), now);

		NoticeVersion current = noticeVersionRepository
				.findFirstByNotice_IdOrderByVersionNumberDesc(notice.getId())
				.orElse(null);
		if (current != null && supersedes(current.getOfficialRevision(), snapshot.officialRevision())) {
			notice.recordContentVerified(now);
			return CheckOutcome.CONTENT_VERIFIED_UNCHANGED;
		}
		if (current != null && sameSnapshot(current, snapshot, originals)) {
			// Otherwise a field outside the files (such as chgDt) would trigger a full download every hour.
			current.refreshSourceMetadataHash(originals.sourceMetadataHash());
			notice.recordContentVerified(now);
			return CheckOutcome.CONTENT_VERIFIED_UNCHANGED;
		}

		int nextVersionNumber = current == null ? 1 : current.getVersionNumber() + 1;
		NoticeVersion savedVersion = noticeVersionRepository.save(new NoticeVersion(
				notice,
				nextVersionNumber,
				snapshot.officialRevision(),
				snapshot.noticeKind(),
				snapshot.title(),
				snapshot.noticeAgency(),
				snapshot.demandAgency(),
				snapshot.publishedAt(),
				snapshot.bidDeadlineAt(),
				snapshot.sourceUrl(),
				originals.documentRef(),
				originals.sourceMetadataHash(),
				originals.snapshotHash(),
				now
		));
		noticeAttachmentRepository.saveAll(originals.attachments().stream()
				.map(file -> new NoticeAttachment(savedVersion, file.fileName(), file.sourceUrl(), file.storageKey(),
						file.contentSha256(), file.documentKind(), file.sourceSequence()))
				.toList());

		if (nextVersionNumber == 1) {
			checklistAnalysisService.enqueueInitialChecklist(savedVersion, now);
			notice.finishCollection(now);
		} else {
			revisionAnalysisService.enqueueRevision(current, savedVersion, now);
			notice.recordContentVerified(now);
		}
		return CheckOutcome.NEW_VERSION_SAVED;
	}

	private static boolean sameSnapshot(
			NoticeVersion current,
			G2bNoticeSnapshot candidate,
			CollectedOriginals originals
	) {
		return Objects.equals(current.getOfficialRevision(), candidate.officialRevision())
				&& current.getSnapshotHash().equals(originals.snapshotHash());
	}

	private static boolean supersedes(String existing, String received) {
		return existing != null && existing.matches("[0-9]+")
				&& (received == null || new BigInteger(existing).compareTo(new BigInteger(received)) > 0);
	}

	public enum CheckOutcome {
		DISABLED,
		SKIPPED,
		LOOKUP_FAILED,
		NOT_FOUND,
		NO_CHANGE,
		MARKED_ENDED,
		COLLECTION_FAILED,
		CONTENT_VERIFIED_UNCHANGED,
		NEW_VERSION_SAVED
	}

	private record MonitorSnapshot(
			Long noticeId,
			String noticeNumber,
			Notice.ProcurementRoute procurementRoute,
			Instant lastContentVerifiedAt,
			Long latestVersionId,
			String officialRevision,
			String sourceMetadataHash,
			Instant bidDeadlineAt
	) {
	}
}
