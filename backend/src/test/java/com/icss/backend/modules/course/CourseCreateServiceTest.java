package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.dto.CourseSaveRequest;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.*;
import com.icss.backend.modules.course.service.impl.CourseServiceImpl;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.system.dto.*;
import com.icss.backend.modules.system.dto.ScheduleRules.PeriodCounts;
import java.util.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CourseCreateServiceTest {
    CourseRepository courses = mock(CourseRepository.class);
    CourseClassGroupRepository mappings = mock(CourseClassGroupRepository.class);
    SemesterRepository semesters = mock(SemesterRepository.class);
    ScheduleJobRepository jobs = mock(ScheduleJobRepository.class);
    TeacherRepository teachers = mock(TeacherRepository.class);
    ScheduleRuleService rules = mock(ScheduleRuleService.class);
    CourseServiceImpl service = new CourseServiceImpl(courses, mappings, semesters, mock(CourseTaskExcelParser.class),
            mock(ScheduleDataService.class), mock(ClassGroupRepository.class), teachers,
            mock(TeachingTaskRepository.class), mock(TeachingTaskClassRepository.class), jobs, rules,
            mock(com.icss.backend.modules.course.service.CourseDeletionService.class));
    Semester semester;
    CourseSaveRequest request;
    ScheduleRules current;

    @BeforeEach void fixture() {
        semester = new Semester(); semester.setId(7L); semester.setCode("2025-2026-2"); semester.setNeedsSchedule(1);
        when(semesters.findByCodeForUpdate("2025-2026-2")).thenReturn(Optional.of(semester));
        when(semesters.findById(7L)).thenReturn(Optional.of(semester));
        current = new ScheduleRules(new PeriodCounts(4, 4, 4), false, false, 2L);
        when(rules.getSavedRules(semester)).thenReturn(current);
        when(courses.save(any())).thenAnswer(call -> { Course c = call.getArgument(0); c.setId(31L); return c; });
        request = new CourseSaveRequest(); request.setName("  公共英语  "); request.setSemesterCode("2025-2026-2");
        request.setTeacher("  教师甲  "); request.setClassGroup("甲班;乙班;甲班");
        request.setDuration(32); request.setWeeks("1-16"); request.setLessonCount(2); request.setCourseCode("ENG01");
        request.setRequestId("31563726-a624-47b5-91fd-b7a0b5d45811");
    }

    @Test void create_normalizesAndSavesCombinedClassMappings() {
        var result = service.create(request);
        assertEquals("公共英语", result.getName()); assertEquals("教师甲", result.getTeacher());
        assertEquals("ENG01", result.getCourseCode()); assertEquals(List.of("甲班", "乙班"), result.getClassGroups());
        assertTrue(result.isWeeklyScheduled());
        verify(mappings).saveAll(argThat(rows -> ((List<?>) rows).size() == 2));
        verify(jobs).existsBySemesterIdAndStatusIn(7L, List.of("pending", "running"));
    }
    @Test void create_withoutTeacherKeepsEmptyNameAndSkipsUnknownTeacherResource() {
        request.setTeacher(null); var result = service.create(request); assertEquals("", result.getTeacher());
        verify(teachers, never()).save(any());
        Course c = new Course(); c.setTeacherName(""); c.setDefaultLessonCount(2);
        Teacher teacher = new Teacher(); teacher.setId(1L); teacher.setName("unknown");
        TeachingTask task = new TeachingTask(); task.setCourse(c); task.setTeacher(teacher);
        assertNull(new LessonGenerator().generateForTask(task).get(0).getTeacherId());
        c.setTeacherName("unknown"); assertEquals(1L, new LessonGenerator().generateForTask(task).get(0).getTeacherId());
    }
    @Test void create_registersNamedTeacherBeforeFirstSolveSoPreferencesCanBeConfigured() {
        service.create(request);
        verify(teachers).save(argThat(teacher -> "教师甲".equals(teacher.getName()) && teacher.getIsActive() == 1));
    }
    @Test void create_reusesExistingRegisteredTeacherWithoutDuplicate() {
        var teacher = new Teacher(); teacher.setId(41L); teacher.setName("教师甲"); teacher.setIsActive(1);
        when(teachers.findByIsActive(1)).thenReturn(List.of(teacher));
        service.create(request);
        verify(teachers, never()).save(any());
    }
    @Test void create_retryWithSameRequestIdReturnsSameCourseWithoutSecondWrite() {
        ArgumentCaptor<Course> saved = ArgumentCaptor.forClass(Course.class);
        var first = service.create(request); verify(courses).save(saved.capture());
        when(courses.findByCourseCode(saved.getValue().getCourseCode())).thenReturn(Optional.of(saved.getValue()));
        var retry = service.create(request); assertEquals(first.getId(), retry.getId());
        verify(courses, times(1)).save(any()); verify(mappings, times(1)).saveAll(any());
    }
    @Test void create_requestIdCannotBeReusedForChangedInput() {
        ArgumentCaptor<Course> saved = ArgumentCaptor.forClass(Course.class); service.create(request); verify(courses).save(saved.capture());
        when(courses.findByCourseCode(saved.getValue().getCourseCode())).thenReturn(Optional.of(saved.getValue()));
        request.setName("不同课程"); assertThrows(BusinessException.class, () -> service.create(request));
        verify(courses, times(1)).save(any());
    }
    @Test void create_unknownSemesterDoesNotWrite() {
        request.setSemesterCode("missing"); assertThrows(BusinessException.class, () -> service.create(request)); verify(courses, never()).save(any());
    }
    @Test void create_historicalSemesterDoesNotWrite() {
        semester.setNeedsSchedule(0); assertThrows(BusinessException.class, () -> service.create(request)); verify(courses, never()).save(any());
    }
    @Test void create_runningJobDoesNotWrite() {
        when(jobs.existsBySemesterIdAndStatusIn(anyLong(), any())).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.create(request)); verify(courses, never()).save(any());
    }
    @Test void create_emptyOrTooLongClassDoesNotWrite() {
        for (String name : List.of(";;;", "班".repeat(101))) {
            request.setClassGroup(name); assertThrows(BusinessException.class, () -> service.create(request));
        }
        verify(courses, never()).save(any());
    }
    @Test void create_impossibleSpanDoesNotWrite() {
        request.setLessonCount(5); assertThrows(BusinessException.class, () -> service.create(request)); verify(courses, never()).save(any());
    }
    @Test void create_crossPeriodRuleAllowsLongerBlock() {
        when(rules.getSavedRules(semester)).thenReturn(new ScheduleRules(new PeriodCounts(4, 4, 4), false, true, 2L));
        request.setLessonCount(8); assertEquals(8, service.create(request).getLessonCount());
    }
}
