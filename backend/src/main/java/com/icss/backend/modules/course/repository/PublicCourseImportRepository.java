package com.icss.backend.modules.course.repository;
import com.icss.backend.modules.course.entity.PublicCourseImport;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
public interface PublicCourseImportRepository extends JpaRepository<PublicCourseImport, Long> {
    Optional<PublicCourseImport> findBySemesterId(Long semesterId);
}
