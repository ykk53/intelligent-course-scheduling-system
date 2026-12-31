package com.icss.backend.modules.course.repository;

import com.icss.backend.modules.course.entity.Course;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CourseRepository extends JpaRepository<Course, Long> {

    @Query("SELECT c FROM Course c WHERE c.isActive = 1 AND " +
            "(:semesterId IS NULL OR c.semesterId = :semesterId) AND (" +
            ":keyword IS NULL OR :keyword = '' OR " +
            "LOWER(c.courseName) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(COALESCE(c.courseCode, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(COALESCE(c.teacherName, '')) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(COALESCE(c.classGroup, '')) LIKE LOWER(CONCAT('%', :keyword, '%')))" )
    Page<Course> pageByKeyword(@Param("keyword") String keyword, @Param("semesterId") Long semesterId, Pageable pageable);

    List<Course> findBySemesterIdAndIsActive(Long semesterId, Integer isActive);

    java.util.Optional<Course> findByCourseCode(String courseCode);

    long deleteBySemesterId(Long semesterId);
}
