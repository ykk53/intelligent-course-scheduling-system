package com.icss.backend.modules.schedule.optimization;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.service.RequirementParserClient;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationTimetableTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentTrialTest {
    private Prepare request(String scope,String requirements) {
        return new Prepare("session","request","term",Mode.INSERT,scope,Set.of(),Set.of(),true,1200,60000L,requirements,null);
    }
    @Test void scopePinsOtherClassesAndSharedTasks() {
        var shared=new TaskFact(3,null,"合班课",null,"理论","甲老师",1L,"本部",false,2,Map.of("甲",1L,"乙",2L),"1-16");
        var tasks=List.of(task(1,"甲",1,2),task(2,"乙",2,2),shared,task(4,"乙",2,2));
        var req=OptimizationInputService.trialScope(request("甲",""),tasks,Set.of(2L,3L));
        assertEquals(Set.of(2L,3L),req.lockedCourseIds());
        assertEquals(Set.of(1L),req.requestedCourseIds());
        assertFalse(req.allowCrossClass());
        assertThrows(BusinessException.class,()->OptimizationInputService.trialScope(request("丙",""),tasks,Set.of()));
    }
    @Test void fullScopeCoversPendingTasksWithoutLocalInsertionLimit() {
        var catalog=java.util.stream.LongStream.rangeClosed(1,26).mapToObj(id->task(id,"甲",1,2)).toList();
        var req=OptimizationInputService.trialScope(request("",""),catalog,Set.of(1L));
        assertEquals(25,req.requestedCourseIds().size());
        assertFalse(req.requestedCourseIds().contains(1L));
    }
    @Test void explicitTeacherBanCompilesOfflineThroughNativeRules() {
        var base=snapshot(List.of(task(1,"甲",1,2),task(2,"甲",2,2)),List.of(),Set.of(1L,2L),Set.of(),false,RequirementSet.EMPTY);
        var s=new Snapshot(base.version(),request("甲","教师1周四下午禁排"),base.baselines(),base.rules(),base.currentRules(),
                base.catalog(),base.slots(),base.preferences(),base.inheritedRequirements(),base.effectiveRequirements(),
                base.solveOptions(),base.history(),List.of(),List.of(),null,null,null,0,null);
        var parser=mock(RequirementParserClient.class);
        var service=new OptimizationInputService(null,null,null,null,null,null,null,null,parser,null,null,null,null);
        var result=service.compileTrial(s);
        assertTrue(result.issues().isEmpty());
        var rule=result.effectiveRequirements().rules().get(0);
        assertEquals(RequirementRule.Priority.MUST,rule.priority());
        assertEquals(Set.of(1L),rule.courseIds());
        assertEquals(Set.of(405,406,407,408),rule.cells());
        var next=new Snapshot(s.version(),request("甲","教师2周一上午禁排"),s.baselines(),s.rules(),s.currentRules(),
                s.catalog(),s.slots(),s.preferences(),result.effectiveRequirements(),result.effectiveRequirements(),
                s.solveOptions(),s.history(),List.of(),List.of(),null,null,null,0,null);
        var inherited=service.compileTrial(next).effectiveRequirements().rules();
        assertEquals(2,inherited.stream().map(RequirementRule::id).distinct().count());
        verifyNoInteractions(parser);
    }
    @Test void teacherAliasMustNotWidenToAll() {
        var candidates=List.of("张甲","张乙").stream().map(name->new RequirementContracts.Candidate(
                name,RequirementContracts.ScopeType.TEACHER,name,name,Set.of(1L),Set.of())).toList();
        var error=assertThrows(BusinessException.class,()->TrialTimeRequirements.parse("张老师每周四下午禁排",candidates));
        assertTrue(error.getMessage().contains("张甲") && error.getMessage().contains("张乙"));
        assertTrue(TrialTimeRequirements.parse("不是周四下午禁排",candidates).isEmpty());
    }
}
