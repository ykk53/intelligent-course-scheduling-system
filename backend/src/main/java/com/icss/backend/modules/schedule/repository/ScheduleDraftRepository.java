package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.ScheduleDraft;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface ScheduleDraftRepository extends JpaRepository<ScheduleDraft, Long> {
    List<ScheduleDraft> findBySemesterIdOrderById(Long semesterId);
    List<ScheduleDraft> findBySemesterIdAndSlotIsNotNullOrderBySlot(Long semesterId);
    Optional<ScheduleDraft> findBySemesterIdAndSlot(Long semesterId, Integer slot);
    boolean existsBySemesterIdAndSlotIsNull(Long semesterId);
}
