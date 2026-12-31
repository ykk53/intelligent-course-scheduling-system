package com.icss.backend.modules.schedule.optimization;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.solver.SolverFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OptimizationTimetableTest {
    @Test void publicCourseMetadataIsInheritedPinnedAndValidatedDuringOptimization() {
        var fixed=new TaskFact(1L,null,"公共课",null,null,"教师",1L,null,false,2,Map.of("甲",1L),"1-16周","教室",false,9L,1,1);
        var s=snapshot(List.of(fixed),List.of(p(1,"甲",1,1,2)),Set.of(),Set.of(),true,RequirementSet.EMPTY);
        assertTrue(OptimizationTimetable.courses(s,1L).get(1L).isPublicCourse());
        assertTrue(timetable.build(s,s.baselines().workbench(),Set.of(),Set.of(1L),false).getLessons().get(0).isPinned());
        assertThrows(BusinessException.class,()->timetable.validate(s,List.of(p(1,"甲",2,1,2)),Set.of(),"test",1L));
    }
    static final SolverFactory<TimetableSolution> FACTORY=SolverFactory.create(new TimefoldConfig().solverConfig());
    final RequirementContextService hashes=mock(RequirementContextService.class);
    final OptimizationTimetable timetable=new OptimizationTimetable(ScoreManager.create(FACTORY),hashes);
    @BeforeEach void hash() throws Exception {when(hashes.hash(org.mockito.ArgumentMatchers.any())).thenAnswer(a->{try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new ObjectMapper().writeValueAsBytes(a.getArgument(0))));}catch(Exception e){throw new RuntimeException(e);}});}
    @Test void teacherAdjacentDaysSurvivesFrozenSnapshotAndOptimizationBuild() throws Exception {
        var s=snapshot(List.of(task(1,"甲",1,2),task(2,"乙",1,2)),
                List.of(p(1,"甲",1,1,2),p(2,"乙",5,1,2)),Set.of(),Set.of(),false,RequirementSet.EMPTY);
        s.solveOptions().setPreferTeacherCourseAdjacentDaysEnabled(true);
        var mapper=new ObjectMapper().findAndRegisterModules();
        var restored=mapper.readValue(mapper.writeValueAsBytes(s),Snapshot.class);
        var built=timetable.build(restored,restored.baselines().workbench(),Set.of(),Set.of(1L,2L),true);
        assertTrue(built.getSolveOptions().isPreferTeacherCourseAdjacentDaysEnabled());
        var contribution=ScoreManager.<TimetableSolution,ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore>create(FACTORY)
                .explain(built).getConstraintMatchTotalMap().values().stream()
                .filter(c->c.getConstraintName().equals(TeacherCourseDayPreference.CONSTRAINT))
                .mapToLong(c->c.getScore().softScore(TimetableScorePolicy.PREFERENCE)).sum();
        assertEquals(-3L*TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT,contribution);
    }
    static PlacementDTO p(long id,String cls,int day,int start,int span){var p=new PlacementDTO();p.setCourseId(id);p.setClassName(cls);p.setDay(OptimizationTimetable.DAYS.get(day-1));p.setStartUnit(start);p.setSpan(span);return p;}
    static TaskFact task(long id,String cls,long teacher,int span){return new TaskFact(id,null,"课程"+id,null,"理论", "教师"+teacher,teacher,"本部",false,span,Map.of(cls,(long)cls.charAt(0)),"1-16");}
    static Snapshot snapshot(List<TaskFact> tasks,List<PlacementDTO> w,Set<Long> requested,Set<Long> locked,boolean overlap,RequirementSet requirements) {
        var req=new Prepare("session",UUID.randomUUID().toString(),"OPT-TEST",requested.isEmpty()?Mode.BALANCE:Mode.INSERT,"甲",requested,locked,true,12,1000L,"",null);
        List<Slot> slots=new ArrayList<>();for(int d=1;d<=5;d++)for(int p=1;p<=12;p++)slots.add(new Slot(d*100+p,d,p));
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),overlap,false,1L);
        return new Snapshot(1,req,new Baselines(w,w,w,w,null,false,"test"),rules,rules,tasks,slots,List.of(),requirements,requirements,new ScheduleSolveOptions(),List.of(),List.of(),List.of(),null,null,null,0,null);
    }
    @Test void completeMoveAndInsertKeepMergedClassesAndSpans() {
        var a=new TaskFact(1,null,"合班课",null,"理论","甲师",1L,"本部",false,2,Map.of("甲",1L,"乙",2L),"1-16");
        var before=List.of(p(1,"甲",1,1,3),p(1,"乙",1,1,3));var s=snapshot(List.of(a,task(2,"甲",2,2)),before,Set.of(2L),Set.of(),false,RequirementSet.EMPTY);
        var c=timetable.validate(s,List.of(p(1,"甲",2,1,3),p(1,"乙",2,1,3),p(2,"甲",1,1,2)),Set.of(2L),"test",1L);
        assertEquals(1,c.moved());assertEquals(1,c.inserted());assertEquals(2,c.optimizationChanges().size());assertEquals(3,c.placements().size());
    }
    @ParameterizedTest @ValueSource(strings={"missing","duplicate","shortened","unselected","partialMerge","locked"})
    void invalidCoverageNeverBecomesCandidate(String variant) {
        var before=List.of(p(1,"甲",1,1,2));var tasks=List.of(task(1,"甲",1,2),task(2,"甲",2,2),task(3,"甲",3,2));
        var s=snapshot(tasks,before,Set.of(2L),variant.equals("locked")?Set.of(1L):Set.of(),false,RequirementSet.EMPTY);
        List<PlacementDTO> result=switch(variant){case "missing"->List.of(p(2,"甲",2,1,2));case "duplicate"->List.of(p(1,"甲",1,1,2),p(1,"甲",2,1,2),p(2,"甲",3,1,2));case "shortened"->List.of(p(1,"甲",1,1,1),p(2,"甲",2,1,2));case "unselected"->List.of(p(1,"甲",1,1,2),p(2,"甲",2,1,2),p(3,"甲",3,1,2));case "partialMerge"->List.of(p(1,"甲",1,1,2));default->List.of(p(1,"甲",2,1,2),p(2,"甲",3,1,2));};
        assertThrows(BusinessException.class,()->timetable.validate(s,result,Set.of(2L),"test",1L));
    }
    @Test void structuralNormalizationAllowsRepairButOldSaveStillRejectsConflict() {
        var s=snapshot(List.of(task(1,"甲",1,2),task(2,"甲",2,2)),List.of(p(1,"甲",1,1,2),p(2,"甲",1,1,2)),Set.of(),Set.of(),false,RequirementSet.EMPTY);var cs=OptimizationTimetable.courses(s,1L);
        assertEquals(2,ManualScheduleValidator.normalize(s.baselines().saved(),cs,1L,s.rules()).size());assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(s.baselines().saved(),cs,1L,s.rules()));
        assertDoesNotThrow(()->timetable.validate(s,List.of(p(1,"甲",1,1,2),p(2,"甲",2,1,2)),Set.of(),"test",1L));
    }
    @Test void overlapConfigurationDoesNotRelaxTeacherConflict() {
        var w=List.of(p(1,"甲",1,1,2));var s=snapshot(List.of(task(1,"甲",1,2),task(2,"甲",1,2)),w,Set.of(2L),Set.of(),true,RequirementSet.EMPTY);
        assertThrows(BusinessException.class,()->timetable.validate(s,List.of(p(1,"甲",1,1,2),p(2,"甲",1,1,2)),Set.of(2L),"test",1L));
        var other=snapshot(List.of(task(1,"甲",1,2),task(2,"甲",2,2)),w,Set.of(2L),Set.of(),true,RequirementSet.EMPTY);
        assertDoesNotThrow(()->timetable.validate(other,List.of(p(1,"甲",1,1,2),p(2,"甲",1,1,2)),Set.of(2L),"test",1L));
    }
    @ParameterizedTest @ValueSource(ints={4,12,0}) void illegalStartCrossPartAndOverflowFail(int start){var s=snapshot(List.of(task(1,"甲",1,2)),List.of(p(1,"甲",1,1,2)),Set.of(),Set.of(),false,RequirementSet.EMPTY);assertThrows(BusinessException.class,()->timetable.validate(s,List.of(p(1,"甲",2,start,2)),Set.of(),"test",1L));}
    @Test void inheritedMustAndRedPreferenceCannotBeLost() {
        var rule=new RequirementRule("must",RequirementRule.Kind.FORBID_TIME,RequirementRule.Direction.AVOID,RequirementRule.Priority.MUST,null,"ALL",Set.of(1L),Set.of(),Set.of(201,202),-1,1,List.of("禁止"),"CONFIRMED",null,"");
        var s=snapshot(List.of(task(1,"甲",1,2)),List.of(p(1,"甲",1,1,2)),Set.of(),Set.of(),false,new RequirementSet(List.of(rule),Map.of()));
        assertThrows(BusinessException.class,()->timetable.validate(s,List.of(p(1,"甲",2,1,2)),Set.of(),"test",1L));
        var red=new Snapshot(s.version(),s.request(),s.baselines(),s.rules(),s.currentRules(),s.catalog(),s.slots(),List.of(new Preference(1L,3,"1-2",-1)),s.inheritedRequirements(),s.effectiveRequirements(),s.solveOptions(),s.history(),s.issues(),s.candidates(),null,null,null,0,null);
        assertThrows(BusinessException.class,()->timetable.validate(red,List.of(p(1,"甲",3,1,2)),Set.of(),"test",1L));
    }
    @Test void metricsUseSpanZerosAndUniqueMergedTasks() {
        var s=snapshot(List.of(task(1,"甲",1,3),task(2,"甲",2,2)),List.of(p(1,"甲",1,1,3),p(2,"甲",1,5,2)),Set.of(),Set.of(),false,RequirementSet.EMPTY);
        var m=OptimizationTimetable.metrics(s,s.baselines().saved());assertEquals(List.of(5,0,0,0,0),m.dailyLoads().get("甲"));assertEquals(25,m.balance());assertEquals(2,m.taskCount());
        var c=timetable.validate(s,List.of(p(1,"甲",1,1,3),p(2,"甲",2,5,2)),Set.of(),"test",1L);assertEquals(13,c.after().balance());assertEquals(5,c.after().totalUnits());
    }
    List<TaskFact> pair(){return List.of(new TaskFact(1,null,"理论实验课","SUB","GIS班","同师",1L,"本部",true,1,Map.of("甲",1L),"1-16"),new TaskFact(2,null,"理论实验课","SUB","GIS班A","同师",1L,"本部",true,1,Map.of("甲",1L),"1-16"));}
    @Test void alreadyScheduledSplitBindingRetainsIndependentMovabilityAndLock() {
        var s=snapshot(pair(),List.of(p(1,"甲",1,1,1),p(2,"甲",2,3,1)),Set.of(),Set.of(1L),false,RequirementSet.EMPTY);
        var problem=timetable.build(s,s.baselines().workbench(),Set.of(),Set.of(2L),true);
        assertEquals(2,problem.getLessons().size());assertTrue(problem.getLessons().stream().allMatch(l->l.getBoundLab()==null));
        assertDoesNotThrow(()->timetable.validate(s,List.of(p(1,"甲",1,1,1),p(2,"甲",3,3,1)),Set.of(),"test",1L));
    }
    @Test void newlyInsertedBindingMustBeCompleteConsecutiveAndTheoryFirst() {
        var s=snapshot(pair(),List.of(),Set.of(1L,2L),Set.of(),false,RequirementSet.EMPTY);
        var problem=timetable.build(s,List.of(),Set.of(1L,2L),Set.of(),true);assertEquals(1,problem.getLessons().size());assertNotNull(problem.getLessons().get(0).getBoundLab());
        assertThrows(BusinessException.class,()->timetable.validate(s,List.of(p(1,"甲",1,1,1),p(2,"甲",2,3,1)),Set.of(1L,2L),"test",1L));
        assertThrows(BusinessException.class,()->timetable.validate(s,List.of(p(1,"甲",1,2,1),p(2,"甲",1,1,1)),Set.of(1L,2L),"test",1L));
        assertDoesNotThrow(()->timetable.validate(s,List.of(p(1,"甲",1,1,1),p(2,"甲",1,2,1)),Set.of(1L,2L),"test",1L));
    }
    @Test void separateLocationMustNotAccidentallyMergeTwoIndependentTasks() {
        var tasks=List.of(new TaskFact(1,null,"理论实验课","SUB","GIS班","同师",1L,"本部",true,1,Map.of("甲",1L),"1-16","位置一"),new TaskFact(2,null,"理论实验课","SUB","GIS班A","同师",1L,"本部",true,1,Map.of("甲",1L),"1-16","位置二"));
        var s=snapshot(tasks,List.of(),Set.of(1L,2L),Set.of(),false,RequirementSet.EMPTY);assertEquals(2,timetable.build(s,List.of(),Set.of(1L,2L),Set.of(),true).getLessons().size());
    }
}
