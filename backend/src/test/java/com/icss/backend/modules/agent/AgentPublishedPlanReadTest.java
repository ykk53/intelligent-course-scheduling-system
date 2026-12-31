package com.icss.backend.modules.agent;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class AgentPublishedPlanReadTest {
 final AgentRuntimeV3Test f=new AgentRuntimeV3Test();
 @BeforeEach void setup(){f.setup();when(f.schedules.getLatestPlanSchedule(AgentRuntimeV3Test.CODE)).thenReturn(plan(4,ScheduleRules.legacy()));}
 @AfterEach void clear(){f.clear();}
 PlanScheduleVO plan(int version,ScheduleRules rules){var plan=new PlanScheduleVO();plan.setPlanId(90L);plan.setPlanName("刚求解");plan.setVersionNo(version);plan.setStatus("published");plan.setRules(rules);var row=new PlanPlacementDTO(901L,10L,"算法","张三","地信221",5,5,2,"1-16");row.setDay("周五");plan.setPlacements(List.of(row));return plan;}
 @Test void sourceVersionAndRuleSnapshotAreIndependentOfSavedSchedule(){
  var c=f.open("published-source");var result=f.tools.execute(c,"read_timetable",f.args("source","latest_plan"));
  assertEquals("ok",result.status());assertEquals(90L,result.scope().get("plan_id"));assertEquals(4,result.scope().get("plan_version"));assertEquals(ScheduleRules.legacy(),result.facts().get("rules"));
  var analysis=f.mapper.valueToTree(result.facts()).path("analysis");assertEquals(1,analysis.path("itemCount").asInt());
  assertTrue(f.mapper.valueToTree(result.facts()).path("placements").get(0).path("time_label").asText().contains("上午"));verify(f.schedules,never()).getScheduleBySemester(anyString());
  String ref=f.mapper.valueToTree(result.facts()).path("placements").get(0).path("row_ref").asText();
  assertThrows(RuntimeException.class,()->AgentChangeSelection.parse(c,AgentRuntimeV3Test.CODE,f.mapper.valueToTree(Map.of("source_ref",result.sourceRef(),"moves",List.of(Map.of("row_ref",ref,"target_day",2,"target_start",1))))));
 }
 @Test void newPlanVersionAndRulesInvalidatePreviousEvidence(){
  var c=f.open("published-change");var old=f.tools.execute(c,"read_timetable",f.args("source","latest_plan"));
  when(f.schedules.getLatestPlanSchedule(AgentRuntimeV3Test.CODE)).thenReturn(plan(5,ScheduleRules.defaults()));
  var changed=f.tools.execute(c,"read_timetable",f.args("source","latest_plan","source_ref",old.sourceRef()));assertEquals("stale",changed.status());assertFalse(c.hasSource(old.sourceRef()));
 }
 @Test void missingPublishedSourceDoesNotFallBackToSaved(){
  when(f.schedules.getLatestPlanSchedule(AgentRuntimeV3Test.CODE)).thenReturn(new PlanScheduleVO());
  var result=f.tools.execute(f.open("no-plan"),"read_timetable",f.args("source","latest_plan"));assertNull(result.sourceRef());assertEquals("published_plan_not_found",result.error().get("code"));verify(f.schedules,never()).getScheduleBySemester(anyString());
 }
 @Test void semesterOnlyResumeCarriesEntityAndCannotRestoreOldReferences(){
  var c=f.open("resume-filter");c.resumeQuery(Map.of("semester_code",AgentRuntimeV3Test.CODE,"teacher_name","张三","source","latest_plan","day",5));
  var result=f.tools.execute(c,"read_timetable",f.args("source","saved","teacher_name","","day",0));assertEquals("latest_plan",result.scope().get("source"));assertEquals("张三",result.scope().get("teacher_name"));assertEquals(5,result.scope().get("day"));
  assertFalse(c.hasSource("old-source"));
 }
 @Test void newScopeReplacesOldDraftSlotAndCourseButKeepsRealNamesForSemesterCorrection(){
  var c=f.open("scope-replacement");f.tools.execute(c,"read_timetable",f.args("source","saved","teacher_name","张三"));
  var memory=AgentQueryMemory.capture(c,Map.of("source","draft","draft_slot",2,"course_name","旧课程","class_name","旧班级"));
  assertEquals("saved",memory.get("source"));assertEquals(0,memory.get("draft_slot"));assertFalse(memory.containsKey("course_name"));assertEquals("",memory.get("class_name"));
  var selected=f.open("id-course-memory");f.tools.execute(selected,"read_timetable",f.args("course_id",10,"class_name","地信221"));
  var task=AgentQueryMemory.capture(selected,Map.of());assertEquals("算法",task.get("course_name"));assertEquals("地信221",task.get("class_name"));assertFalse(task.containsKey("course_id"));
  selected.resumeQuery(task);var again=f.tools.execute(selected,"read_timetable",f.args());assertEquals("算法",again.scope().get("course_name"));assertEquals("地信221",again.scope().get("class_name"));
 }
 @Test void newlyUnresolvedTeacherDoesNotCarryUnrelatedOldClassCourseOrDraftSlot(){
  var c=f.open("new-unknown-teacher");String name="未知完整姓名";c.unresolvedIdentity(AgentRuntimeV3Test.CODE,"teacher",name,List.of());
  c.remember("resolve_entities",f.args(),f.mapper.valueToTree(Map.of("status","empty","scope",Map.of("semester_code",AgentRuntimeV3Test.CODE),"facts",Map.of("resolution",Map.of("query",name,"type","teacher","status","not_found")))));
  var task=AgentQueryMemory.capture(c,Map.of("source","draft","draft_slot",2,"course_name","旧课程","class_name","旧班级"));
  assertEquals(name,task.get("teacher_name"));assertFalse(task.containsKey("class_name"));assertFalse(task.containsKey("course_name"));assertFalse(task.containsKey("draft_slot"));
  var next=f.open("guard-conversation");next.beginIdentityChecks("你是谁",c.identityGuards());assertEquals(task,AgentQueryMemory.capture(next,task));
 }
}
