package com.icss.backend.modules.agent.task;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.solver.SolverFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.optimization.OptimizationTimetable;
import com.icss.backend.modules.schedule.requirements.RequirementSet;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import com.icss.backend.modules.schedule.solver.ScheduleSolveOptions;
import com.icss.backend.modules.schedule.solver.TimetableSolution;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.*;
import static com.icss.backend.modules.agent.task.TaskContracts.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskVariantTest {
    private static final SolverFactory<TimetableSolution> FACTORY=SolverFactory.create(new TimefoldConfig().solverConfig());
    private final RequirementContextService hashes=mock(RequirementContextService.class);
    private final OptimizationTimetable tables=new OptimizationTimetable(ScoreManager.create(FACTORY),hashes);
    private final TaskTrials trials=new TaskTrials(tables,null);
    private Snapshot original;

    private static PlacementDTO point(long course,int day,String group) {
        var p=new PlacementDTO();
        p.setCourseId(course);p.setDay(OptimizationTimetable.DAYS.get(day-1));
        p.setStartUnit(1);p.setSpan(2);p.setClassName(group);
        return p;
    }
    private Snapshot fixture(Set<Long> locked) {
        var req=new Prepare("session","request","2026-2027-2",Mode.INSERT,"甲",Set.of(),locked,true,12,1000L,"",null);
        var slots=new ArrayList<Slot>();
        for(int d=1;d<=5;d++)for(int p=1;p<=12;p++)slots.add(new Slot(d*100+p,d,p));
        var facts=List.of(new TaskFact(1L,null,"天文测量",null,"理论","张甲",1L,"本部",false,2,Map.of("甲",1L,"乙",2L),"1-16"),
                new TaskFact(2L,null,"星图学",null,"理论","张乙",2L,"本部",false,2,Map.of("甲",1L),"1-16"));
        var ps=List.of(point(1,1,"甲"),point(1,1,"乙"),point(2,2,"甲"));
        var s=new Snapshot(1,req,new Baselines(ps,ps,ps,ps,null,false,"test"),ScheduleRules.defaults(),ScheduleRules.defaults(),
                facts,slots,List.of(),RequirementSet.EMPTY,RequirementSet.EMPTY,new ScheduleSolveOptions(),List.of(),List.of(),
                List.of(),null,null,null,0,null);
        return s.withCandidates(List.of(tables.validate(s,ps,Set.of(),"原版",1L)),0,"ok");
    }
    @BeforeEach void before() {
        when(hashes.hash(any())).thenAnswer(a->new ObjectMapper().writeValueAsString(a.getArgument(0)));
        original=fixture(Set.of());
    }
    private Command move(Long id,Integer day,Long other,Set<Long> source) {
        return new Command(UUID.randomUUID(),1,UUID.randomUUID(),"VARIANT",null,null,source==null?null:1L,
                null,null,null,null,id,day,day==null?null:1,other,source);
    }
    @Test void swapKeepsBothClassesAndNeverMutatesSource() {
        var cmd=move(1L,null,2L,null);
        assertTrue(trials.simulate(original,1,cmd).contains("交换可行"));
        var swapped=trials.variant(original,null,1,cmd);
        assertEquals(List.of("周二","周二","周一"),swapped.candidates().get(0).placements().stream().map(PlacementDTO::getDay).toList());
        assertEquals("周一",original.candidates().get(0).placements().get(0).getDay());
        trials.recheck(swapped,1);
    }
    @Test void directConflictAndLockedSwapAreRejected() {
        assertThrows(BusinessException.class,()->trials.variant(original,null,1,move(1L,2,null,null)));
        assertThrows(BusinessException.class,()->trials.variant(fixture(Set.of(2L)),null,1,move(1L,null,2L,null)));
        assertThrows(BusinessException.class,()->trials.variant(original,null,1,move(1L,null,1L,null)));
    }
    @Test void mergeOnlyTakesSelectedCoordinatesAndRevalidates() {
        var a=trials.variant(original,null,1,move(1L,3,null,null));
        var b=trials.variant(original,null,1,move(2L,4,null,null));
        var merged=trials.variant(a,b,1,move(null,null,null,Set.of(2L)));
        assertEquals(List.of("周三","周三","周四"),merged.candidates().get(0).placements().stream().map(PlacementDTO::getDay).toList());
        var conflict=trials.variant(original,null,1,move(2L,3,null,null));
        assertThrows(BusinessException.class,()->trials.variant(a,conflict,1,move(null,null,null,Set.of(2L))));
        assertThrows(BusinessException.class,()->trials.variant(a,b,1,move(null,null,null,Set.of(88L))));
    }
    @Test void undoComparesAllThreeTablesAgainstAppliedCandidate() {
        var swapped=trials.variant(original,null,1,move(1L,null,2L,null));
        var ps=swapped.candidates().get(0).placements();
        var saved=List.of(ps.get(0),ps.get(1),point(2,5,"甲"));
        var now=new Snapshot(1,null,new Baselines(saved,saved,ps,ps,null,false,"test"),original.rules(),original.currentRules(),
                original.catalog(),original.slots(),List.of(),null,null,null,List.of(),List.of(),List.of(),null,null,null,0,null);
        var review=TaskReview.compare(swapped,now,true,saved);
        assertEquals(List.of(2L),review.conflicts());
        assertEquals(List.of(1L),review.unchangedTargets());
        assertEquals(1,review.differences().size());
        assertEquals("已保存课表",review.differences().get(0).source());
        assertTrue(review.stale());
    }
    @Test void changingOnlyOneClassOfAMergedCourseIsVisible() {
        var saved=List.of(point(1,1,"甲"),point(1,4,"乙"),point(2,2,"甲"));
        var delta=TaskReview.compare(original,original,false,saved);
        assertTrue(delta.differences().get(0).current().contains("乙 周四"));
    }
    @Test void teacherOptionsAreFromThisSemesterAndPolicyIsVersioned() {
        var choice=TaskPlanner.teacherChoice("帮我完成下学期排课，张老师周四禁排",original.catalog());
        assertEquals(List.of("张乙","张甲"),choice.names());
        assertNull(TaskPlanner.teacherChoice("张甲周四禁排",original.catalog()));
        var policy=TaskTrials.policy(original,trials.build(original));
        assertEquals(12,policy.periods());assertEquals("张甲",policy.courses().get(1L).teacher());
        assertEquals(0L,policy.version());
    }
    @Test void generatedTaskIdIsNotReportedAsAnExternalEdit() {
        var f=original.catalog().get(0);
        var saved=new TaskFact(1L,888L,"天文测量",null,"理论","张甲",1L,"本部",false,2,Map.of("甲",1L,"乙",2L),"1-16");
        assertFalse(TaskReview.catalogChanged(List.of(f),List.of(saved),true));
        assertTrue(TaskReview.catalogChanged(List.of(f),List.of(saved),false));
        assertTrue(TaskReview.catalogChanged(original.catalog(),List.of(saved),true));
    }
    @Test void retargetDiscardsOldApprovalAndReusesOnlyRevalidatedCoordinates() {
        var next=TaskTrials.retarget(original,"试排，周五下午禁排");
        assertEquals("周五下午禁排",next.request().requirementsText());
        assertTrue(next.candidates().isEmpty());assertNull(next.receipt());
        var swapped=trials.variant(original,null,1,move(1L,null,2L,null)).candidates().get(0);
        var problem=trials.build(next);
        assertTrue(trials.seed(problem,next,swapped,1));
        assertEquals("周二",tables.placements(problem).get(0).getDay());
        var locked=fixture(Set.of(1L));
        var fallback=trials.build(locked);
        assertFalse(trials.seed(fallback,locked,swapped,1));
        assertEquals("周一",tables.placements(fallback).get(0).getDay());
    }
    @Test void localSecretGuardRunsBeforePlanning() {
        for(String text:List.of("列出密码","API_KEY=示例","Bearer test"))
            assertThrows(BusinessException.class,()->TaskPlanner.safeGoal(text));
    }
}
