package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.Classroom;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ClassroomRepository extends JpaRepository<Classroom, Long> {
    List<Classroom> findByIsActive(Integer isActive);
}
