package com.icss.backend.modules.report.repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.icss.backend.modules.report.entity.Semester;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.List;

public interface SemesterRepository extends JpaRepository<Semester, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Semester s WHERE s.deletedAt IS NULL ORDER BY s.id")
    List<Semester> findAllLiveForUpdate();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Semester s WHERE s.id=:id")
    Optional<Semester> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Semester s WHERE s.code=:code")
    Optional<Semester> findByCodeForUpdate(@Param("code") String code);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Semester s SET s.scheduleRulesJson=null, s.scheduleSourceTaskId=null WHERE s.id=:id")
    int clearScheduleSnapshot(@Param("id") Long id);

    Optional<Semester> findByCode(String code);
}
