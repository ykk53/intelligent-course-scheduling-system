package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.ScheduleDraft;
import com.icss.backend.modules.schedule.repository.ScheduleDraftRepository;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduleDraftDeleteTest {
    final SemesterRepository semesters = mock(SemesterRepository.class);
    final CourseRepository courses = mock(CourseRepository.class);
    final ScheduleDraftRepository drafts = mock(ScheduleDraftRepository.class);
    final ScheduleRuleService rules = mock(ScheduleRuleService.class);
    final ObjectMapper mapper = new ObjectMapper();
    final Map<Long, ScheduleDraft> stored = new LinkedHashMap<>();
    final ScheduleDraftService service = new ScheduleDraftService(semesters, courses, drafts, rules, mapper,
            mock(ScheduleParticipationService.class), mock(com.icss.backend.modules.schedule.service.impl.TheoryLabBindingServiceImpl.class),
            new ScheduleExclusionService(courses, semesters, mock(com.icss.backend.modules.schedule.repository.ScheduleJobRepository.class),
                    mock(com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository.class), rules, mapper));
    Semester semester;
    long nextId;

    @BeforeEach void setup() {
        semester = new Semester(); semester.setId(1L); semester.setNeedsSchedule(1);
        when(semesters.findByCode("pending")).thenReturn(Optional.of(semester));
        when(semesters.findByCodeForUpdate("pending")).thenReturn(Optional.of(semester));
        when(courses.findBySemesterIdAndIsActive(1L, 1)).thenReturn(List.of());
        when(rules.getSaveRules(any(), any())).thenReturn(ScheduleRules.defaults());
        when(rules.serialize(any())).thenAnswer(call -> mapper.writeValueAsString(call.getArgument(0)));
        when(drafts.saveAndFlush(any())).thenAnswer(call -> {
            ScheduleDraft value = call.getArgument(0);
            if (value.getId() == null) ReflectionTestUtils.setField(value, "id", ++nextId);
            stored.put(value.getId(), value); return value;
        });
        when(drafts.findBySemesterIdAndSlot(anyLong(), anyInt())).thenAnswer(call -> stored.values().stream()
                .filter(d -> Objects.equals(d.getSemesterId(), call.getArgument(0)) && Objects.equals(d.getSlot(), call.getArgument(1))).findFirst());
        when(drafts.findById(anyLong())).thenAnswer(call -> Optional.ofNullable(stored.get(call.getArgument(0))));
        when(drafts.existsBySemesterIdAndSlotIsNull(anyLong())).thenAnswer(call -> stored.values().stream()
                .anyMatch(d -> Objects.equals(d.getSemesterId(), call.getArgument(0)) && d.getSlot() == null));
        when(drafts.findBySemesterIdAndSlotIsNotNullOrderBySlot(anyLong())).thenAnswer(call -> stored.values().stream()
                .filter(d -> Objects.equals(d.getSemesterId(), call.getArgument(0)) && d.getSlot() != null)
                .sorted(Comparator.comparing(ScheduleDraft::getSlot)).toList());
        UserSession session = new UserSession(); session.setUserId(7L); AuthContext.set(session);
    }
    @AfterEach void cleanup() { AuthContext.clear(); }
    ScheduleDraftVO save(int slot, String name) {
        var request = new ScheduleDraftSaveRequest(); request.setName(name); request.setExpectedVersion(0L);
        request.setPlacements(List.of()); request.setRulesVersion(0L);
        return service.save("pending", slot, request);
    }
    void three() { save(1, "A"); save(2, "B"); save(3, "C"); }
    List<ScheduleDraftVO> delete(int slot) {
        var row = service.detail("pending", slot);
        return service.delete("pending", slot, row.id(), row.version());
    }
    void names(List<ScheduleDraftVO> result, String... expected) {
        assertEquals(Arrays.asList(expected), result.stream().map(ScheduleDraftVO::name).toList());
        assertEquals(List.of(1,2,3), result.stream().map(ScheduleDraftVO::slot).toList());
    }
    @Test void deleteMiddle_shouldMoveThirdIntoSecondAndEmptyThird() {
        three(); Long third = service.detail("pending", 3).id();
        names(delete(2), "A", "C", null);
        assertEquals(third, service.detail("pending", 2).id());
        assertThrows(BusinessException.class, () -> service.detail("pending", 3));
    }
    @Test void deleteFirst_shouldMoveAllFollowingPositionsOnce() { three(); names(delete(1), "B", "C", null); }
    @Test void deleteLast_shouldPreserveFirstAndSecond() { three(); names(delete(3), "A", "B", null); }
    @Test void existingEmptyPosition_shouldShiftAsAListPosition() {
        save(1, "A"); save(3, "C"); names(delete(1), null, "C", null);
    }
    @Test void repeatDeletion_shouldEventuallyLeaveThreeEmptyPositions() {
        three(); delete(1); delete(1); names(delete(1), null, null, null);
        var fresh = save(1, "D"); assertTrue(fresh.id() > 3); names(service.list("pending"), "D", null, null);
    }
    @Test void staleIdentityOrVersion_shouldNotDeleteAReplacement() {
        three(); var old = service.detail("pending", 2); delete(1);
        assertThrows(BusinessException.class, () -> service.delete("pending", 2, old.id(), old.version()));
        var current = service.detail("pending", 2);
        assertThrows(BusinessException.class, () -> service.delete("pending", 2, current.id(), current.version()+1));
        names(service.list("pending"), "B", "C", null);
        var overwrite = new ScheduleDraftSaveRequest(); overwrite.setExpectedDraftId(old.id());
        overwrite.setExpectedVersion(old.version()); overwrite.setName("旧窗口覆盖"); overwrite.setPlacements(List.of());
        assertThrows(BusinessException.class, () -> service.save("pending", 2, overwrite));
    }
    @Test void deletingAppliedSource_shouldKeepItsRulesAfterSlotIsReused() {
        three(); var source = service.detail("pending", 2); delete(2);
        var request = new ScheduleSaveRequest(); request.setSourceDraftId(source.id());
        request.setSourceDraftSlot(2); request.setSourceDraftVersion(source.version());
        assertEquals(ScheduleRules.defaults(), service.resolveRules(semester, request));
        assertNull(stored.get(source.id()).getSlot());
        var replacement = service.detail("pending", 2);
        assertNotEquals(source.id(), replacement.id());
    }
    @Test void movingAppliedSource_shouldResolveByIdentityDespiteItsOldSlot() {
        three(); var source = service.detail("pending", 3); delete(2); save(3, "D");
        var request = new ScheduleSaveRequest(); request.setSourceDraftId(source.id());
        request.setSourceDraftSlot(3); request.setSourceDraftVersion(source.version());
        assertEquals(ScheduleRules.defaults(), service.resolveRules(semester, request));
        assertEquals(source.id(), service.detail("pending", 2).id());
    }
    @Test void deletedSourceFromAnotherSemester_shouldNotBeAccepted() {
        three(); var source = service.detail("pending", 1); stored.get(source.id()).setSemesterId(2L);
        var request = new ScheduleSaveRequest(); request.setSourceDraftId(source.id()); request.setSourceDraftVersion(source.version());
        assertThrows(BusinessException.class, () -> service.resolveRules(semester, request));
    }
    @Test void oldWindowWithoutIdentity_shouldReloadInsteadOfSavingTheWrongSourceAfterDeletion() {
        three(); delete(1);
        var source = new ScheduleSaveRequest(); source.setSourceDraftSlot(1); source.setSourceDraftVersion(1L);
        assertThrows(BusinessException.class, () -> service.resolveRules(semester, source));
        var overwrite = new ScheduleDraftSaveRequest(); overwrite.setName("旧窗口");
        overwrite.setPlacements(List.of()); overwrite.setExpectedVersion(1L);
        assertThrows(BusinessException.class, () -> service.save("pending", 1, overwrite));
        names(service.list("pending"), "B", "C", null);
    }
    @Test void emptySlotMissingVersionHistoryAndUnsignedDelete_shouldReject() {
        assertThrows(BusinessException.class, () -> service.delete("pending", 1, 1L, 1L));
        three(); var row = service.detail("pending", 1);
        assertThrows(BusinessException.class, () -> service.delete("pending", 1, row.id(), null));
        semester.setNeedsSchedule(0);
        assertThrows(BusinessException.class, () -> service.delete("pending", 1, row.id(), row.version()));
        semester.setNeedsSchedule(1); AuthContext.clear();
        assertThrows(BusinessException.class, () -> service.delete("pending", 1, row.id(), row.version()));
        assertEquals(1, stored.get(row.id()).getSlot());
    }
}
