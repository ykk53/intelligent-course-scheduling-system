package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.SchedulePlan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface SchedulePlanRepository extends JpaRepository<SchedulePlan, Long> {

    Optional<SchedulePlan> findBySemesterIdAndIsLatest(Long semesterId, Integer isLatest);

    List<SchedulePlan> findBySemesterIdOrderByVersionNoDesc(Long semesterId);

    @Query("SELECT sp.id FROM SchedulePlan sp WHERE sp.semester.id = :semesterId")
    List<Long> findIdsBySemesterId(@Param("semesterId") Long semesterId);

    @Modifying
    @Query(value = "DELETE FROM export_record WHERE semester_id = :semesterId", nativeQuery = true)
    int deleteExportRecordsBySemesterId(@Param("semesterId") Long semesterId);

    @Modifying
    @Query("DELETE FROM SchedulePlan sp WHERE sp.id IN :planIds")
    int deleteByIdIn(@Param("planIds") List<Long> planIds);

    @Modifying
    @Query("UPDATE SchedulePlan sp SET sp.isLatest = 0 WHERE sp.semester.id = :semesterId AND sp.isLatest = 1")
    void unsetLatestBySemesterId(@Param("semesterId") Long semesterId);
}
