package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.ClassGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface ClassGroupRepository extends JpaRepository<ClassGroup, Long> {
    List<ClassGroup> findBySemesterId(Long semesterId);

    @Modifying
    @Query("DELETE FROM ClassGroup cg WHERE cg.semesterId = :semesterId")
    int deleteBySemesterId(@Param("semesterId") Long semesterId);
}
