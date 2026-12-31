package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.ScheduleJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ScheduleJobRepository extends JpaRepository<ScheduleJob, Long> {

    @Modifying
    @Query("UPDATE ScheduleJob j SET j.resultSummaryJson = :summary WHERE j.id = :id AND j.status = 'running'")
    int updateRunningScoreSnapshot(@Param("id") Long id, @Param("summary") String summary);
    boolean existsBySemesterIdAndStatusIn(Long semesterId, List<String> statuses);

    @Modifying
    @Query("UPDATE ScheduleJob j SET j.status='failed', j.finishedAt=:finishedAt, j.errorMessage=:reason "
            + "WHERE j.semester.id=:semesterId AND j.status IN ('pending','running') AND j.createdAt<:startedBefore")
    int failInterruptedBefore(@Param("semesterId") Long semesterId,
            @Param("startedBefore") LocalDateTime startedBefore, @Param("finishedAt") LocalDateTime finishedAt,
            @Param("reason") String reason);
    List<ScheduleJob> findBySemesterIdOrderByCreatedAtDesc(Long semesterId);
    // Sort only small scalar values: sorting full jobs also sorts their large JSON payloads in MySQL.
    @Query("SELECT j.id FROM ScheduleJob j WHERE j.semester.id=:semesterId AND j.status=:status "
            + "ORDER BY j.createdAt DESC,j.id DESC")
    List<Long> findRecentIds(@Param("semesterId") Long semesterId, @Param("status") String status, Pageable pageable);

    default List<ScheduleJob> findTop24BySemesterIdAndStatusOrderByCreatedAtDescIdDesc(Long semesterId,String status) {
        var ids=findRecentIds(semesterId,status,PageRequest.of(0,24));
        if(ids.isEmpty())return List.of();
        var jobs=findAllById(ids).stream().collect(java.util.stream.Collectors.toMap(ScheduleJob::getId,job->job));
        return ids.stream().map(jobs::get).filter(java.util.Objects::nonNull).toList();
    }
    Optional<ScheduleJob> findFirstBySemesterIdAndCreatedByOrderByCreatedAtDesc(Long semesterId,Long createdBy);
}
