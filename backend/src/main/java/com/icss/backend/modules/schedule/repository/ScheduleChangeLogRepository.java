package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.ScheduleChangeLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ScheduleChangeLogRepository extends JpaRepository<ScheduleChangeLog, Long> {

    Optional<ScheduleChangeLog> findFirstBySemesterIdAndActorIdOrderByIdDesc(Long semesterId, Long actorId);

    Optional<ScheduleChangeLog> findFirstBySemesterIdAndActorIdAndActionTypeOrderByIdDesc(
            Long semesterId, Long actorId, String actionType);

    List<ScheduleChangeLog> findBySemesterIdOrderByIdDesc(Long semesterId, Pageable pageable);
}
