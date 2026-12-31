package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.ScheduleDraft;
import com.icss.backend.modules.schedule.repository.ScheduleDraftRepository;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduleDraftServiceTest {
    final SemesterRepository semesters = mock(SemesterRepository.class);
    final CourseRepository courses = mock(CourseRepository.class);
    final ScheduleDraftRepository drafts = mock(ScheduleDraftRepository.class);
    final ScheduleRuleService rules = mock(ScheduleRuleService.class);
    final ObjectMapper mapper = new ObjectMapper();
    final ScheduleDraftService service = new ScheduleDraftService(semesters, courses, drafts, rules, mapper,
            mock(ScheduleParticipationService.class), mock(com.icss.backend.modules.schedule.service.impl.TheoryLabBindingServiceImpl.class),
            new ScheduleExclusionService(courses, semesters, mock(com.icss.backend.modules.schedule.repository.ScheduleJobRepository.class),
                    mock(com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository.class), rules, mapper));
    Semester semester;
    Course course;
    ScheduleDraft saved;

    @BeforeEach void setup() throws Exception {
        semester = new Semester(); semester.setId(1L); semester.setNeedsSchedule(1); semester.setIsActive(1);
        when(semesters.findByCode("pending")).thenReturn(Optional.of(semester));
        when(semesters.findByCodeForUpdate("pending")).thenReturn(Optional.of(semester));
        course = new Course(); course.setId(11L); course.setSemesterId(1L); course.setIsActive(1);
        course.setCourseName("数学"); course.setTeacherName("教师甲"); course.setClassGroup("甲;乙"); course.setDefaultLessonCount(2);
        when(courses.findBySemesterIdAndIsActive(1L, 1)).thenReturn(List.of(course));
        when(rules.getSaveRules(any(), any())).thenReturn(ScheduleRules.defaults());
        when(rules.serialize(any())).thenAnswer(invocation -> mapper.writeValueAsString(invocation.getArgument(0)));
        when(drafts.findBySemesterIdAndSlot(anyLong(), anyInt())).thenAnswer(invocation ->
            saved != null && saved.getSlot().equals(invocation.getArgument(1)) ? Optional.of(saved) : Optional.empty());
        when(drafts.saveAndFlush(any())).thenAnswer(invocation -> { saved = invocation.getArgument(0); return saved; });
        when(drafts.findBySemesterIdAndSlotIsNotNullOrderBySlot(1L)).thenAnswer(invocation -> saved == null ? List.of() : List.of(saved));
        UserSession session = new UserSession(); session.setUserId(7L); AuthContext.set(session);
    }
    @AfterEach void clear() { AuthContext.clear(); }
    ScheduleDraftSaveRequest request() {
        var request = new ScheduleDraftSaveRequest(); request.setName("第一方案"); request.setExpectedVersion(0L);
        request.setRulesVersion(0L);
        var placement = new PlacementDTO(); placement.setCourseId(11L); placement.setClassName("甲");
        placement.setDay("周一"); placement.setStartUnit(1); placement.setSpan(2);
        request.setPlacements(List.of(placement)); return request;
    }
    @Test void campusChange_shouldInvalidateSavedDraftAndAbsentCampusShouldStayCompatible() {
        service.save("pending", 1, request());
        assertEquals(2,service.detail("pending",1).placements().size());
        course.setCampus("下沙");
        assertThrows(BusinessException.class,()->service.detail("pending",1));
        course.setCampus(null);
        assertEquals(2,service.detail("pending",1).placements().size());
    }
    @Test void emptyList_shouldHaveThreeUnnamedSlots() {
        var result = service.list("pending"); assertEquals(3, result.size());
        assertTrue(result.stream().allMatch(row -> row.name() == null && row.version() == 0));
    }
    @Test void existingPendingSemester_shouldNotRequireUnrelatedActiveFlag() {
        semester.setIsActive(0);
        assertEquals(3, service.list("pending").size());
        assertEquals("第一方案", service.save("pending", 1, request()).name());
    }
    @Test void save_shouldCompleteSharedClassesAndKeepServerRules() {
        service.save("pending", 1, request());
        var result = service.detail("pending", 1);
        assertEquals(2, result.placements().size()); assertEquals(ScheduleRules.defaults(), result.rules());
        assertEquals(7L, saved.getUpdatedBy()); assertEquals(1, result.courseCount());
    }
    @Test void namedEmptyTimetable_shouldRemainAnOccupiedSlot() {
        var request = request(); request.setPlacements(List.of()); service.save("pending", 2, request);
        var row = service.list("pending").get(1); assertEquals("第一方案", row.name()); assertEquals(0, row.courseCount());
    }
    @Test void overwrite_shouldRequireTheDisplayedVersion() {
        service.save("pending", 1, request());
        assertThrows(BusinessException.class, () -> service.save("pending", 1, request()));
        var request = request(); request.setExpectedVersion(1L); request.setName("重命名");
        assertEquals(2, service.save("pending", 1, request).version());
    }
    @Test void blankOrLongName_shouldRejectWithoutWriting() {
        var request = request(); request.setName("   "); assertThrows(BusinessException.class, () -> service.save("pending", 1, request));
        request.setName("课".repeat(51)); assertThrows(BusinessException.class, () -> service.save("pending", 1, request));
        verify(drafts, never()).saveAndFlush(any());
    }
    @Test void history_shouldRejectListReadAndWrite() {
        semester.setNeedsSchedule(0);
        assertThrows(BusinessException.class, () -> service.list("pending"));
        assertThrows(BusinessException.class, () -> service.detail("pending", 1));
        assertThrows(BusinessException.class, () -> service.save("pending", 1, request()));
    }
    @Test void invalidSlot_shouldRejectRatherThanCreateFourthScheme() {
        for (int slot : new int[]{0, 4, -1}) assertThrows(BusinessException.class, () -> service.save("pending", slot, request()));
    }
    @Test void missingSlot_shouldRejectApplication() { assertThrows(BusinessException.class, () -> service.detail("pending", 1)); }
    @Test void courseImportOrEdit_shouldInvalidateExistingDraft() {
        service.save("pending", 1, request()); course.setCourseName("重导课程");
        assertFalse(service.list("pending").get(0).valid());
        assertThrows(BusinessException.class, () -> service.detail("pending", 1));
    }
    @Test void appliedDraft_shouldUseItsOwnRulesWhenCurrentRulesChange() {
        service.save("pending", 1, request()); reset(rules);
        var request = new ScheduleSaveRequest(); request.setSourceDraftSlot(1); request.setSourceDraftVersion(1L);
        assertEquals(ScheduleRules.defaults(), service.resolveRules(semester, request)); verifyNoInteractions(rules);
    }
    @Test void staleSourceOrIncompleteSource_shouldRejectSaving() {
        service.save("pending", 1, request()); var request = new ScheduleSaveRequest(); request.setSourceDraftSlot(1);
        assertThrows(BusinessException.class, () -> service.resolveRules(semester, request));
        request.setSourceDraftVersion(2L); assertThrows(BusinessException.class, () -> service.resolveRules(semester, request));
    }
    @Test void illegalPlacement_shouldRejectBeforeReplacingDraft() {
        service.save("pending", 1, request()); var request = request(); request.setExpectedVersion(1L);
        request.getPlacements().get(0).setDay("周日");
        assertThrows(BusinessException.class, () -> service.save("pending", 1, request)); assertEquals(1L, saved.getVersion());
    }
    @Test void unsignedWrite_shouldReject() { AuthContext.clear(); assertThrows(BusinessException.class, () -> service.save("pending", 1, request())); }
    @Test void excludedCourseInLegacyDraftRemainsApplicableWithoutPersistingRestoration() {
        service.save("pending", 1, request()); saved.setParticipationJson(null); course.setScheduleExcluded(true);
        assertTrue(service.list("pending").get(0).valid());
        var detail = service.detail("pending", 1);
        assertEquals(List.of(11L), detail.participatingCourseIds()); assertEquals(1, detail.coursesToRestore().size());
        assertTrue(course.isScheduleExcluded()); assertEquals(2, detail.placements().size());
    }
    @Test void newSnapshotIncludesParticipatingButUnplacedCourses() {
        var r = request(); r.setPlacements(List.of()); service.save("pending", 1, r); course.setScheduleExcluded(true);
        var detail = service.detail("pending", 1);
        assertEquals(List.of(11L), detail.participatingCourseIds()); assertEquals(1, detail.coursesToRestore().size());
        assertTrue(detail.placements().isEmpty()); assertTrue(course.isScheduleExcluded());
    }
    @Test void appliedDraftRulesCanResolveWhileCourseIsManuallyExcluded() {
        service.save("pending", 1, request()); course.setScheduleExcluded(true);
        var r = new ScheduleSaveRequest(); r.setSourceDraftSlot(1); r.setSourceDraftVersion(1L);
        assertEquals(ScheduleRules.defaults(), service.resolveRules(semester, r)); assertTrue(course.isScheduleExcluded());
    }
}
