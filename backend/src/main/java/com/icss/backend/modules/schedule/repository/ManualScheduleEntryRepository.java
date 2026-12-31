package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ManualScheduleEntryRepository extends JpaRepository<ManualScheduleEntry, Long> {

    boolean existsBySemesterId(Long semesterId);

    List<ManualScheduleEntry> findBySemesterIdOrderBySortOrderAscIdAsc(Long semesterId);

    @Modifying
    @Query("DELETE FROM ManualScheduleEntry mse WHERE mse.semesterId = :semesterId")
    int deleteBySemesterId(@Param("semesterId") Long semesterId);
}
