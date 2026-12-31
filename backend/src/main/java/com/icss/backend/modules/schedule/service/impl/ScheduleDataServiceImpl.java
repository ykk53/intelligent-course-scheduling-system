package com.icss.backend.modules.schedule.service.impl;

import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.common.exception.BusinessException;

import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import com.icss.backend.modules.schedule.repository.SchedulePlanItemRepository;
import com.icss.backend.modules.schedule.repository.SchedulePlanRepository;
import com.icss.backend.modules.schedule.repository.TeachingTaskClassRepository;
import com.icss.backend.modules.schedule.repository.TeachingTaskRepository;
import com.icss.backend.modules.schedule.service.ScheduleDataService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ScheduleDataServiceImpl implements ScheduleDataService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.optimization.OptimizationLifecycleService optimizationLifecycle;

    private final ManualScheduleEntryRepository manualScheduleEntryRepository;
    private final ClassGroupRepository classGroupRepository;
    private final SchedulePlanRepository schedulePlanRepository;
    private final SchedulePlanItemRepository schedulePlanItemRepository;
    private final TeachingTaskRepository teachingTaskRepository;
    private final TeachingTaskClassRepository teachingTaskClassRepository;
    private final LessonRepository lessonRepository;
    private final SemesterRepository semesterRepository;

    @PersistenceContext
    private EntityManager entityManager;

    public ScheduleDataServiceImpl(
            ManualScheduleEntryRepository manualScheduleEntryRepository,
            ClassGroupRepository classGroupRepository,
            SchedulePlanRepository schedulePlanRepository,
            SchedulePlanItemRepository schedulePlanItemRepository,
            TeachingTaskRepository teachingTaskRepository,
            TeachingTaskClassRepository teachingTaskClassRepository,
            LessonRepository lessonRepository,
            SemesterRepository semesterRepository) {
        this.manualScheduleEntryRepository = manualScheduleEntryRepository;
        this.classGroupRepository = classGroupRepository;
        this.schedulePlanRepository = schedulePlanRepository;
        this.schedulePlanItemRepository = schedulePlanItemRepository;
        this.teachingTaskRepository = teachingTaskRepository;
        this.teachingTaskClassRepository = teachingTaskClassRepository;
        this.lessonRepository = lessonRepository;
        this.semesterRepository = semesterRepository;
    }

    @Override
    @Transactional
    public void clearBySemester(Long semesterId) {
        if (semesterRepository.clearScheduleSnapshot(semesterId) != 1) {
            throw new BusinessException(4004, "学期不存在");
        }
        if(optimizationLifecycle!=null)optimizationLifecycle.invalidate(semesterId);
        List<Long> teachingTaskIds = teachingTaskRepository.findIdsBySemesterId(semesterId);
        List<Long> schedulePlanIds = schedulePlanRepository.findIdsBySemesterId(semesterId);

        manualScheduleEntryRepository.deleteBySemesterId(semesterId);
        entityManager.flush();
        entityManager.clear();

        // Export records and plan items both reference the old plans/classes.
        schedulePlanRepository.deleteExportRecordsBySemesterId(semesterId);
        entityManager.flush();
        entityManager.clear();

        if (!schedulePlanIds.isEmpty()) {
            schedulePlanItemRepository.deleteByPlanIdIn(schedulePlanIds);
            entityManager.flush();
            entityManager.clear();
            schedulePlanRepository.deleteByIdIn(schedulePlanIds);
            entityManager.flush();
            entityManager.clear();
        }

        if (!teachingTaskIds.isEmpty()) {
            lessonRepository.deleteByTeachingTaskIdIn(teachingTaskIds);
            entityManager.flush();
            entityManager.clear();
            teachingTaskClassRepository.deleteByTeachingTaskIdIn(teachingTaskIds);
            entityManager.flush();
            entityManager.clear();
            teachingTaskRepository.deleteByIdIn(teachingTaskIds);
            entityManager.flush();
            entityManager.clear();
        }

        // Class groups are parents of plan items and teaching-task assignments.
        classGroupRepository.deleteBySemesterId(semesterId);
        entityManager.flush();
        entityManager.clear();
    }
}
