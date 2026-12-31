package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.TeacherPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TeacherPreferenceRepository extends JpaRepository<TeacherPreference, Long> {
    List<TeacherPreference> findBySemesterId(Long semesterId);
    List<TeacherPreference> findBySemesterIdAndTeacherId(Long semesterId, Long teacherId);
}
