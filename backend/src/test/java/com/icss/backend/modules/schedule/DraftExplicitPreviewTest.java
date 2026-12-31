package com.icss.backend.modules.schedule;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DraftExplicitPreviewTest {
    final ScheduleDraftService drafts=mock(ScheduleDraftService.class);
    final SemesterRepository semesters=mock(SemesterRepository.class);
    final CourseRepository courses=mock(CourseRepository.class);
    final ScheduleRuleService rules=mock(ScheduleRuleService.class);
    final DraftLessonMoveService service=new DraftLessonMoveService(drafts,semesters,courses,rules);
    final ScheduleRules snapshot=ScheduleRules.defaults();
    List<PlacementDTO> rows;
    Course first,second;
    @BeforeEach void setup() {
        var semester=new Semester();semester.setId(1L);
        when(semesters.findByCode("pending")).thenReturn(Optional.of(semester));
        first=course(10L,"甲");second=course(20L,"甲");
        rows=new ArrayList<>(List.of(row(10L,"甲",1),row(20L,"甲",3)));
        when(courses.findBySemesterIdAndIsActive(1L,1)).thenAnswer(call->List.of(first,second));
        when(drafts.detail("pending",1)).thenAnswer(call->new ScheduleDraftVO(1,"方案",7L,null,2,true,null,
                rows,snapshot,null,99L,List.of(10L,20L),List.of(),null));
    }
    Course course(long id,String classes) {
        var course=new Course();course.setId(id);course.setSemesterId(1L);course.setIsActive(1);
        course.setCourseName("课程"+id);course.setTeacherName("教师"+id);course.setClassGroup(classes);return course;
    }
    PlacementDTO row(long course,String name,int start) {
        var row=new PlacementDTO();row.setCourseId(course);row.setClassName(name);row.setDay("周一");row.setStartUnit(start);row.setSpan(2);return row;
    }
    DraftLessonMoveService.ExplicitMove move(long id,int source,int target) {
        return new DraftLessonMoveService.ExplicitMove(id,1,source,2,Set.of("甲"),1,target);
    }
    @Test void swapIsValidatedAsACombinedFinalStateWithoutSavingOrMutatingDraft() {
        var plan=service.previewExplicit("pending",1,99L,7L,snapshot,List.of(move(10,1,3),move(20,3,1)));
        assertEquals(2,plan.getMoves().size());assertEquals(2,plan.getMoves().get(0).getTargetSpan());
        assertEquals(1,rows.get(0).getStartUnit());assertEquals(3,rows.get(1).getStartUnit());
        verify(drafts,never()).savePlacements(anyString(),anyInt(),any(),anyLong(),anyList());
        verifyNoInteractions(rules);
    }
    @Test void nativeClassAndTeacherConflictsRemainHardAndDoNotSave() {
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,snapshot,List.of(move(10,1,3))));
        // With different classes, the teacher conflict must still block.
        second.setClassGroup("乙");second.setTeacherName(first.getTeacherName());rows.get(1).setClassName("乙");
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,snapshot,List.of(move(10,1,3))));
        verify(drafts,never()).savePlacements(anyString(),anyInt(),any(),anyLong(),anyList());
    }
    @Test void incompleteCombinedClassScopeAndInconsistentSourceAreRejected() {
        first.setClassGroup("甲;乙");rows.add(row(10L,"乙",1));
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,snapshot,List.of(move(10,1,7))));
        var complete=new DraftLessonMoveService.ExplicitMove(10L,1,1,2,Set.of("甲","乙"),2,1);
        assertEquals(1,service.previewExplicit("pending",1,99L,7L,snapshot,List.of(complete)).getMoves().size());
        rows.get(2).setStartUnit(3);
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,snapshot,List.of(complete)));
    }
    @Test void staleRevisionRulesAndDuplicateCoursesCannotProduceCandidate() {
        for (long revision:List.of(6L,8L))
            assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,revision,snapshot,List.of(move(10,1,7))));
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,98L,7L,snapshot,List.of(move(10,1,7))));
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,ScheduleRules.legacy(),List.of(move(10,1,7))));
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,snapshot,List.of(move(10,1,7),move(10,1,9))));
    }
    @Test void existingNativeAutoCompletionCannotSilentlyAddOtherClassesDuringPreview() {
        second.setClassGroup("甲;丙");
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,snapshot,List.of(move(10,1,7))));
        assertEquals(2,rows.size());
        verify(drafts,never()).savePlacements(anyString(),anyInt(),any(),anyLong(),anyList());
    }
    @Test void missingSourceDurationIsNotRepairedIntoOnePeriodByPreview() {
        rows.get(0).setSpan(null);
        var move=new DraftLessonMoveService.ExplicitMove(10L,1,1,1,Set.of("甲"),2,1);
        assertThrows(BusinessException.class,()->service.previewExplicit("pending",1,99L,7L,snapshot,List.of(move)));
        assertNull(rows.get(0).getSpan());
    }
}
