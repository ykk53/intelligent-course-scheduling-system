package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.Teacher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface TeacherRepository extends JpaRepository<Teacher, Long> {
    List<Teacher> findByIsActive(Integer isActive);
    Optional<Teacher> findByNameIgnoreCase(String name);

    @Query("SELECT teacher FROM Teacher teacher WHERE teacher.isActive=1 AND EXISTS (SELECT course.id FROM Course course "
            + "WHERE course.semesterId=:semesterId AND course.isActive=1 AND LOWER(TRIM(course.teacherName))=LOWER(teacher.name)) "
            + "ORDER BY teacher.name, teacher.id")
    List<Teacher> findActiveForSemester(@Param("semesterId") Long semesterId);
}
