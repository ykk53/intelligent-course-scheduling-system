package com.icss.backend.modules.course.repository;

import com.icss.backend.modules.course.entity.CourseClassGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface CourseClassGroupRepository extends JpaRepository<CourseClassGroup, Long> {

    List<CourseClassGroup> findByCourseIdIn(Collection<Long> courseIds);

    long deleteByCourseIdIn(Collection<Long> courseIds);
}
