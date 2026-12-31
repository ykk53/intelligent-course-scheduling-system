package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.impl.TeacherPreferenceServiceImpl;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TeacherPreferenceServiceTest {
    final SemesterRepository semesters = mock(SemesterRepository.class);
    final TeacherRepository teachers = mock(TeacherRepository.class);
    final TeacherPreferenceRepository preferences = mock(TeacherPreferenceRepository.class);
    final ScheduleJobRepository jobs = mock(ScheduleJobRepository.class);
    final ScheduleRuleService rules = mock(ScheduleRuleService.class);
    final TeacherPreferenceServiceImpl service = new TeacherPreferenceServiceImpl(semesters, teachers, preferences, jobs, rules, new ObjectMapper());
    Semester semester;
    Teacher teacher;
    List<TeacherPreference> stored;
    @BeforeEach void setup() {
        semester = new Semester(); semester.setId(1L); semester.setCode("term"); semester.setNeedsSchedule(1);
        teacher = new Teacher(); teacher.setId(11L); teacher.setName("教师甲"); teacher.setIsActive(1);
        stored = new ArrayList<>();
        when(semesters.findByCode("term")).thenReturn(Optional.of(semester));
        when(semesters.findByCodeForUpdate("term")).thenReturn(Optional.of(semester));
        when(teachers.findActiveForSemester(1L)).thenReturn(List.of(teacher));
        when(preferences.findBySemesterIdAndTeacherId(1L, 11L)).thenAnswer(i -> List.copyOf(stored));
        when(rules.getCurrentRules()).thenReturn(ScheduleRules.defaults());
        doAnswer(i -> { stored.clear(); return null; }).when(preferences).deleteAll(any());
        when(preferences.saveAllAndFlush(any())).thenAnswer(i -> {
            List<TeacherPreference> saved = i.getArgument(0); long id = 100;
            for (var item : saved) item.setId(id++);
            stored.addAll(saved); return List.copyOf(saved);
        });
    }
    TeacherPreferenceSettings.Slot slot(int day, int period, int level) { return new TeacherPreferenceSettings.Slot(day, period, level); }
    TeacherPreferenceRequest request(List<TeacherPreferenceSettings.Slot> slots) {
        return new TeacherPreferenceRequest("term", 11L, service.getSettings("term", 11L).version(), slots);
    }
    TeacherPreference row(long id, int day, String period, int level) {
        var row = new TeacherPreference(); row.setId(id); row.setSemester(semester); row.setTeacher(teacher);
        row.setDayOfWeek(day); row.setPeriodLabel(period); row.setPreferenceLevel(level); return row;
    }
    @Test void rosterAndReadUseActualTeacherAndSemester() {
        assertEquals(List.of(new TeacherPreferenceSettings.TeacherOption(11L, "教师甲")), service.listTeachers("term"));
        var read = service.getSettings("term", 11L);
        assertEquals("term", read.semester()); assertEquals(11L, read.teacher().id());
        assertTrue(read.slots().isEmpty()); assertTrue(read.writable()); assertEquals(64, read.version().length());
    }
    @Test void unknownInactiveAndCrossSemesterTeachersCannotReadOrWrite() {
        for (Long id : Arrays.asList(null, 0L, 99L)) {
            assertThrows(BusinessException.class, () -> service.getSettings("term", id));
            assertThrows(BusinessException.class, () -> service.saveSettings(new TeacherPreferenceRequest("term", id, "v", List.of())));
        }
        when(teachers.findActiveForSemester(1L)).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> service.getSettings("term", 11L));
        verify(preferences, never()).deleteAll(any());
    }
    @Test void historicalSemesterIsReadableButNotWritable() {
        semester.setNeedsSchedule(0); assertFalse(service.getSettings("term", 11L).writable());
        assertThrows(BusinessException.class, () -> service.saveSettings(request(List.of(slot(1, 1, 1)))));
        verify(preferences, never()).deleteAll(any());
    }
    @Test void deletedAndUnknownSemestersFailExplicitly() {
        assertThrows(BusinessException.class, () -> service.getSettings("missing", 11L));
        assertThrows(BusinessException.class, () -> service.listTeachers(" "));
        semester.setDeletedAt(java.time.LocalDateTime.now());
        assertThrows(BusinessException.class, () -> service.getSettings("term", 11L));
        assertThrows(BusinessException.class, () -> service.saveSettings(new TeacherPreferenceRequest("term", 11L, "v", List.of())));
    }
    @Test void greenRedAndNeutralPersistWithSolverCompatibleLabels() {
        var saved = service.saveSettings(request(List.of(slot(1, 1, 1), slot(2, 3, -1), slot(3, 4, 0))));
        assertEquals(List.of(slot(1, 1, 1), slot(2, 3, -1)), saved.slots());
        assertEquals(List.of("1", "3"), stored.stream().map(TeacherPreference::getPeriodLabel).toList());
        assertEquals(List.of(1, -1), stored.stream().map(TeacherPreference::getPreferenceLevel).toList());
        assertEquals(saved, service.getSettings("term", 11L));
    }
    @Test void allNeutralClearsOnlySelectedTeacher() {
        stored.add(row(1, 1, "1-2", -1));
        assertTrue(service.saveSettings(request(List.of())).slots().isEmpty());
        assertTrue(stored.isEmpty()); verify(preferences, never()).findBySemesterId(any());
    }
    @Test void pendingAndRunningJobsPreventChanges() {
        var request = request(List.of(slot(1, 1, -1)));
        when(jobs.existsBySemesterIdAndStatusIn(1L, List.of("pending", "running"))).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.saveSettings(request));
        verify(preferences, never()).deleteAll(any());
    }
    @Test void stalePreferencesCannotOverwriteLatestSave() {
        var stale = request(List.of(slot(1, 1, 1)));
        stored.add(row(2, 2, "3", -1));
        assertThrows(BusinessException.class, () -> service.saveSettings(stale));
        assertEquals(-1, stored.get(0).getPreferenceLevel()); verify(preferences, never()).deleteAll(any());
    }
    @Test void changedRulesAndSemesterStatusInvalidateVersion() {
        var stale = request(List.of(slot(1, 1, 1)));
        when(rules.getCurrentRules()).thenReturn(new ScheduleRules(new ScheduleRules.PeriodCounts(3, 3, 3), false, false, 1L));
        assertThrows(BusinessException.class, () -> service.saveSettings(stale));
        verify(preferences, never()).deleteAll(any());
    }
    @Test void teacherRenameInvalidatesOldDialog() {
        var stale = request(List.of(slot(1, 1, 1))); teacher.setName("已改名");
        assertThrows(BusinessException.class, () -> service.saveSettings(stale));
    }
    @Test void malformedAndDuplicateSlotsAreRejectedBeforeDeletion() {
        for (var slots : List.of(List.of(slot(0, 1, 1)), List.of(slot(6, 1, 1)), List.of(slot(1, 0, 1)),
                List.of(slot(1, 13, 1)), List.of(slot(1, 1, 2)), List.of(slot(1, 1, -2)),
                List.of(slot(1, 1, 1), slot(1, 1, -1)))) {
            assertThrows(BusinessException.class, () -> service.saveSettings(request(slots)));
        }
        assertThrows(BusinessException.class, () -> service.saveSettings(request(Arrays.asList((TeacherPreferenceSettings.Slot) null))));
        verify(preferences, never()).deleteAll(any());
    }
    @Test void supportsMaximumConfiguredPeriodsWithoutFixedTwelve() {
        when(rules.getCurrentRules()).thenReturn(new ScheduleRules(new ScheduleRules.PeriodCounts(6, 6, 6), false, false, 4L));
        assertEquals(List.of(slot(5, 18, -1)), service.saveSettings(request(List.of(slot(5, 18, -1)))).slots());
    }
    @Test void preservesLegacyWeekendAndPeriodsOutsideShrunkGrid() {
        stored.add(row(1, 1, "10-12", -1)); stored.add(row(2, 6, "1-2", 2));
        when(rules.getCurrentRules()).thenReturn(new ScheduleRules(new ScheduleRules.PeriodCounts(3, 3, 3), false, false, 4L));
        assertEquals(5, service.getSettings("term", 11L).retainedSlotCount());
        var saved = service.saveSettings(request(List.of(slot(1, 2, 1))));
        assertEquals(5, saved.retainedSlotCount()); assertEquals(6, stored.size());
        assertTrue(stored.stream().anyMatch(p -> p.getDayOfWeek() == 6 && p.getPreferenceLevel() == 2));
    }
    @Test void legacyRangeReadExpandsAndNegativeWinsOverlappingGreen() {
        stored.add(row(1, 1, "1-3", 1)); stored.add(row(2, 1, "2", -1));
        assertEquals(List.of(slot(1, 1, 1), slot(1, 2, -1), slot(1, 3, 1)), service.getSettings("term", 11L).slots());
    }
    @Test void corruptLegacyRowsAreNotSilentlyOverwritten() {
        for (String range : List.of("wrong", "2-1", "1-20", "1-2-3")) {
            stored.clear(); stored.add(row(1, 1, range, -1));
            assertThrows(BusinessException.class, () -> service.getSettings("term", 11L));
        }
        verify(preferences, never()).deleteAll(any());
    }
    @Test void versionsCannotBeReusedAcrossTeachersOrSemesters() {
        var stale = request(List.of(slot(1, 1, 1)));
        Teacher other = new Teacher(); other.setId(12L); other.setName("教师甲"); other.setIsActive(1);
        when(teachers.findActiveForSemester(1L)).thenReturn(List.of(teacher, other));
        assertThrows(BusinessException.class, () -> service.saveSettings(new TeacherPreferenceRequest("term", 12L, stale.version(), stale.slots())));
        verify(preferences, never()).deleteAll(any());
    }
}
