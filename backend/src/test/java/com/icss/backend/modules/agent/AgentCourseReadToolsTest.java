package com.icss.backend.modules.agent;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentCourseReadToolsTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    @BeforeEach void setup(){fixture.setup();}
    @AfterEach void clear(){fixture.clear();}
    Course course(long id,String name,String teacher) {
        var value=new Course();value.setId(id);value.setCourseName(name);value.setTeacherName(teacher);value.setClassGroup("地信221");return value;
    }
    @Test void focusUsesTheExactClickedOccurrenceAndRejectsAnUnsavedPosition() {
        var click=fixture.args("semester",AgentRuntimeV3Test.CODE,"className","地信221","courseId",10L,
                "day","周一","startUnit",4,"span",1,"courseName","过期名称");
        var found=fixture.tools.pageFocus(AgentRuntimeV3Test.CODE,click,"这门能挪到白天吗");
        assertEquals("算法",found.get("course_name")); assertEquals(4,found.get("start"));
        ((com.fasterxml.jackson.databind.node.ObjectNode)click).put("startUnit",3);
        assertThrows(BusinessException.class,()->fixture.tools.pageFocus(AgentRuntimeV3Test.CODE,click,"这门呢"));
        assertThrows(BusinessException.class,()->fixture.tools.pageFocus("2020-2021-1",click,"这门呢"));
    }
    @Test void exactCourseUsesSemesterMetadataAndPartialMatchRequiresConfirmation() {
        var result=fixture.tools.execute(fixture.open("exact"),"resolve_entities",fixture.args("entity_type","course","name"," 算 法 "));
        assertEquals("ok",result.status());var resolution=(Map<?,?>)result.facts().get("resolution");
        assertEquals(10L,resolution.get("course_id"));assertEquals("算法",resolution.get("canonical_name"));
        assertEquals("ambiguous",fixture.tools.execute(fixture.open("partial"),"resolve_entities",fixture.args("entity_type","course","name","算")).status());
        assertEquals("empty",fixture.tools.execute(fixture.open("absent"),"resolve_entities",fixture.args("entity_type","course","name","数据库")).status());
        verifyNoInteractions(fixture.entities,fixture.schedules);
    }
    @Test void duplicateNamesResolveTheNameAndExposeTasksWithoutGuessingAnId() {
        when(fixture.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(course(10,"算法","张三"),course(11,"算法","李四")));
        var result=fixture.tools.execute(fixture.open("duplicate"),"resolve_entities",fixture.args("entity_type","course","name","算法"));
        assertEquals("ok",result.status());var resolution=(Map<?,?>)result.facts().get("resolution");assertEquals(true,resolution.get("requires_task_selection"));
        assertFalse(resolution.containsKey("course_id"));assertEquals(2,((List<?>)resolution.get("candidates")).size());
    }
    @Test void courseIdAndNameNarrowRowsAndTheirScopeCannotReuseWholeTimetableSource() {
        when(fixture.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(course(10,"算法","张三"),course(11,"数据库","李四")));
        var database=fixture.row(3,6);database.setCourseId(11L);
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of(fixture.row(1,1),database));
        when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var context=fixture.open("course-scope");var all=fixture.tools.execute(context,"read_timetable",fixture.args());
        assertThrows(BusinessException.class,()->fixture.tools.execute(context,"read_timetable",fixture.args("course_id",11,"source_ref",all.sourceRef())));
        var selected=fixture.tools.execute(context,"read_timetable",fixture.args("course_id",11,"course_name","数 据 库"));
        assertEquals(1,selected.facts().get("total_matching"));assertEquals(11L,selected.scope().get("course_id"));
        var row=(Map<?,?>)((List<?>)selected.facts().get("placements")).get(0);assertEquals(11L,row.get("course_id"));
        assertEquals(0,fixture.tools.execute(fixture.open("incompatible"),"read_timetable",fixture.args("course_id",10,"course_name","数据库")).facts().get("total_matching"));
    }
    @Test void unknownCourseAndInvalidIdCannotReadWholeTimetable() {
        for(var args:List.of(fixture.args("course_id",999),fixture.args("course_name","不存在")))
            assertEquals("empty",fixture.tools.execute(fixture.open(UUID.randomUUID().toString()),"read_timetable",args).status());
        for(Object id:List.of(-1,0,1.5,"10",9007199254740992L))
            assertThrows(BusinessException.class,()->fixture.tools.execute(fixture.open(UUID.randomUUID().toString()),"read_timetable",fixture.args("course_id",id)));
        verifyNoInteractions(fixture.schedules);
    }
    @Test void oneDayAnalysisCannotClaimWholeWeekDistribution() {
        var day=fixture.tools.execute(fixture.open("one-day"),"analyze_timetable",fixture.args("day",1));
        assertFalse(((com.fasterxml.jackson.databind.JsonNode)day.facts().get("analysis")).has("distribution"));
        var week=fixture.tools.execute(fixture.open("whole-week"),"analyze_timetable",fixture.args());
        assertEquals(1,((com.fasterxml.jackson.databind.JsonNode)week.facts().get("analysis")).path("distribution").path("teachingDayCount").asInt());
    }
}
