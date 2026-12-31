package com.icss.backend.modules.report.repository;

import com.icss.backend.modules.report.entity.SemesterManagementState;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import java.util.Optional;

public interface SemesterManagementRepository extends JpaRepository<SemesterManagementState, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SemesterManagementState s where s.id=1")
    Optional<SemesterManagementState> lockState();
}
