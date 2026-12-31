package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.TeachingTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface TeachingTaskRepository extends JpaRepository<TeachingTask, Long> {

    List<TeachingTask> findBySemesterId(Long semesterId);

    @Query("SELECT tt.id FROM TeachingTask tt WHERE tt.semester.id = :semesterId")
    List<Long> findIdsBySemesterId(@Param("semesterId") Long semesterId);

    @Modifying
    @Query("DELETE FROM TeachingTask tt WHERE tt.id IN :taskIds")
    int deleteByIdIn(@Param("taskIds") List<Long> taskIds);

    @Query("SELECT DISTINCT tt FROM TeachingTask tt " +
           "JOIN FETCH tt.course " +
           "JOIN FETCH tt.teacher " +
           "LEFT JOIN FETCH tt.classAssignments ttc " +
           "LEFT JOIN FETCH ttc.classGroup " +
           "WHERE tt.semester.id = :semesterId " +
           "AND tt.course.isActive = 1")
    List<TeachingTask> findBySemesterIdWithDetails(@Param("semesterId") Long semesterId);
}
