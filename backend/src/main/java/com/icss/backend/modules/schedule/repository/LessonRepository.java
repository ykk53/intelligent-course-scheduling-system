package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.Lesson;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface LessonRepository extends JpaRepository<Lesson, Long> {

    @Query("SELECT l FROM Lesson l " +
           "JOIN FETCH l.teachingTask tt " +
           "JOIN FETCH tt.teacher " +
           "WHERE tt.semester.id = :semesterId")
    List<Lesson> findBySemesterIdWithDetails(@Param("semesterId") Long semesterId);

    @Query("SELECT l FROM Lesson l " +
           "JOIN FETCH l.teachingTask tt " +
           "JOIN FETCH tt.course " +
           "JOIN FETCH tt.teacher " +
           "WHERE tt.semester.id = :semesterId AND l.timeslot IS NOT NULL " +
           "ORDER BY l.sortOrder ASC, l.id ASC")
    List<Lesson> findAssignedBySemesterId(@Param("semesterId") Long semesterId);

    @Query("SELECT l FROM Lesson l " +
           "JOIN FETCH l.teachingTask tt " +
           "JOIN FETCH tt.course " +
           "JOIN FETCH tt.teacher " +
           "WHERE tt.semester.id = :semesterId")
    List<Lesson> findBySemesterId(@Param("semesterId") Long semesterId);

    @Modifying
    @Query("DELETE FROM Lesson l WHERE l.teachingTask.id IN :taskIds")
    int deleteByTeachingTaskIdIn(@Param("taskIds") List<Long> taskIds);
}
