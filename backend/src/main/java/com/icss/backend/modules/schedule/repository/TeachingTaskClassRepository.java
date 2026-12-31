package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.TeachingTaskClass;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface TeachingTaskClassRepository extends JpaRepository<TeachingTaskClass, Long> {
    List<TeachingTaskClass> findByTeachingTaskIdIn(List<Long> taskIds);

    @Modifying
    @Query("DELETE FROM TeachingTaskClass ttc WHERE ttc.teachingTask.id IN :taskIds")
    int deleteByTeachingTaskIdIn(@Param("taskIds") List<Long> taskIds);
}
