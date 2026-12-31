package com.icss.backend.modules.schedule.repository;

import com.icss.backend.modules.schedule.entity.RequirementPreparation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

public interface RequirementPreparationRepository extends JpaRepository<RequirementPreparation,String> {
    @Query("select p.semesterId from RequirementPreparation p where p.id=:id and p.actorId=:actor")
    Optional<Long> findOwnedSemesterId(@Param("id")String id,@Param("actor")Long actor);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from RequirementPreparation p where p.id=:id")
    Optional<RequirementPreparation> findForUpdate(@Param("id")String id);
    Optional<RequirementPreparation> findByActorIdAndRequestId(Long actorId,String requestId);
    Optional<RequirementPreparation> findByTaskId(String taskId);
    @Modifying
    @Query("delete from RequirementPreparation p where p.actorId=:actor and p.semesterId=:semester and p.taskId is null and p.status<>'CONSUMED' and p.updatedAt<:cutoff")
    int deleteRetainedUnconsumed(@Param("actor")Long actor,@Param("semester")Long semester,@Param("cutoff")java.time.LocalDateTime cutoff);
}
