package com.bidpatch.server.notice.checklist.repository;

import com.bidpatch.server.notice.checklist.domain.ChecklistItem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChecklistItemRepository extends JpaRepository<ChecklistItem, Long> {

	List<ChecklistItem> findByChecklist_IdOrderByPositionAsc(Long checklistId);

	boolean existsByChecklist_Id(Long checklistId);

	long countByChecklist_Id(Long checklistId);
}
