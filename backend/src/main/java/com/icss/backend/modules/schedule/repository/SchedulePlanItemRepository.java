package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.dto.PlanPlacementDTO;
import com.icss.backend.modules.schedule.entity.SchedulePlanItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface SchedulePlanItemRepository extends JpaRepository<SchedulePlanItem, Long> {
    List<SchedulePlanItem> findByPlanId(Long planId);

    @Query("SELECT new com.icss.backend.modules.schedule.dto.PlanPlacementDTO(" +
            "spi.id, c.id, c.courseName, t.name, cg.className, spi.dayOfWeek, spi.startUnit, spi.spanUnits, spi.weeksText) " +
            "FROM SchedulePlanItem spi " +
            "JOIN spi.teachingTask tt JOIN tt.course c JOIN spi.teacher t JOIN spi.classGroup cg " +
            "WHERE spi.plan.id = :planId " +
            "ORDER BY spi.dayOfWeek, spi.startUnit, cg.className")
    List<PlanPlacementDTO> findPlanPlacements(@Param("planId") Long planId);

    @Modifying
    @Query("DELETE FROM SchedulePlanItem spi WHERE spi.plan.id = :planId")
    int deleteByPlanId(@Param("planId") Long planId);

    @Modifying
    @Query("DELETE FROM SchedulePlanItem spi WHERE spi.plan.id IN :planIds")
    int deleteByPlanIdIn(@Param("planIds") List<Long> planIds);
}
