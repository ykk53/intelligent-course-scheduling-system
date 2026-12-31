package com.icss.backend.modules.system.repository;

import com.icss.backend.modules.system.entity.SystemSettings;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SystemSettingsRepository extends JpaRepository<SystemSettings, Long> {
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE SystemSettings s SET s.morningPeriods=:morning, s.afternoonPeriods=:afternoon, "
            + "s.eveningPeriods=:evening, s.allowCourseOverlap=:overlap, s.allowCrossPeriod=:cross, "
            + "s.solveTimeLimitMinutes=COALESCE(:minutes,s.solveTimeLimitMinutes), "
            + "s.version=s.version+1, s.updatedBy=:userId, s.updatedAt=:now WHERE s.id=1 AND s.version=:version")
    int updateSettings(@Param("morning") int morning, @Param("afternoon") int afternoon,
                       @Param("evening") int evening, @Param("overlap") boolean overlap,
                       @Param("cross") boolean cross, @Param("version") long version,
                       @Param("userId") Long userId, @Param("now") LocalDateTime now,
                       @Param("minutes") Integer minutes);
}
