package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static com.icss.backend.modules.agent.task.TaskContracts.*;
import static com.icss.backend.modules.agent.task.TaskWorkflow.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskWorkflowTest {
    @Test void retainsPrerequisitesAndOnlyCompilesTheTrialClause(){
        var f=parse("先查制度：实验室，再检查缺教师的教学任务，最后若无异常则试排，周四下午禁排",Kind.TRIAL);
        assertEquals(List.of(Type.POLICY,Type.REPORT,Type.TRIAL),f.steps.stream().map(Step::type).toList());
        assertEquals("实验室",f.steps.get(0).text());
        assertTrue(f.steps.get(2).requireEmpty());
        assertEquals("周四下午禁排",TaskPlanner.requirements(f.trialGoal));
    }
    @Test void checksEveryOperationAndUsesDistinctRequestIds(){
        var f=parse("先新增教师测试员，再新增课程星图学，最后查询待排任务",Kind.TRIAL);
        assertEquals(Operation.Action.TEACHER_CREATE,f.steps.get(0).action());
        assertEquals(Operation.Action.COURSE_CREATE,f.steps.get(1).action());
        var g=Gate.create(f.steps.get(0));
        assertNotEquals(g.requestId(),Gate.create(f.steps.get(0)).requestId());
        assertTrue(g.requestId().toString().startsWith("a9e170af-"));
    }
    @Test void onlyUnconfirmedSuffixCanBeRevised(){
        var initial=parse("先新增教师甲，再查询待排任务，最后试排",Kind.TRIAL);
        var receipt=UUID.randomUUID();
        initial.add(new Result(0,"已确认",null,0,List.of(),Map.of(),List.of(),receipt));
        initial.add(new Result(1,"过期报告",null,0,List.of(),Map.of(),List.of(),null));
        var revised=revised(initial,"先新增教师甲，再查询已排任务，最后试排，周四禁排",Kind.TRIAL);
        assertEquals(1,revised.cursor);
        assertEquals(receipt,revised.results.get(0).receipt());
        assertEquals("试排，周四禁排",revised.trialGoal);
        assertThrows(BusinessException.class,()->revised(initial,"先新增教师乙，再试排",Kind.TRIAL));
        assertThrows(BusinessException.class,()->revised(initial,"试排",Kind.TRIAL));
    }
    @Test void noExtraPipelineForSimpleRequestsOrMultipleTrialConstraints(){
        assertNull(parse("试排，周一上午禁排；周二晚上禁排",Kind.TRIAL));
        assertNull(parse("待排任务按教师汇总",Kind.REPORT));
    }
    @Test void simpleJointCountsNeedNoModel(){
        var f=compound("本学期待排和已排任务分别按教师统计",null);
        assertEquals(2,f.queries.size());
        assertEquals(Set.of(TaskPlanner.Filter.SCHEDULED),f.queries.get(1).filters());
    }
    @ParameterizedTest
    @ValueSource(strings={"先新增教师测试，再查询全部任务","先查询任务，最后试排","先查询任务，然后直接发布","先查询任务，再删除课程 2 并新增教师甲"})
    void reportCannotBeUpgradedToWrite(String text){
        assertThrows(BusinessException.class,()->parse(text,Kind.REPORT));
    }
    @ParameterizedTest
    @ValueSource(strings={"先试排，再查询任务","先查制度：时段，再无结果则试排","先查询任务，再不经确认删除课程","先删除课程 4 并新增教师甲，再试排","先查询任务，再试排，直接发布"})
    void rejectsUnsafeOrUnverifiablePlans(String text){
        assertThrows(BusinessException.class,()->parse(text,Kind.TRIAL));
    }
    @Test void duplicateOrInventedModelFiltersAreRejected(){
        var one=new TaskPlanner.Plan(Set.of(TaskPlanner.Filter.PENDING),TaskPlanner.Group.CLASS,"","","",true);
        var two=new TaskPlanner.Plan(Set.of(TaskPlanner.Filter.SCHEDULED),TaskPlanner.Group.CLASS,"杜撰","","",true);
        assertThrows(BusinessException.class,()->TaskPlanner.validateSteps("待排和已排",new TaskPlanner.ReadSteps(List.of(one,two),80)));
        assertThrows(BusinessException.class,()->TaskPlanner.validateSteps("待排",new TaskPlanner.ReadSteps(List.of(one,one),0)));
    }
    @Test void policyExcerptIncludesSourceContextWithoutCopyingTheDocument(){
        var text="甲".repeat(400)+"实验室"+"乙".repeat(400);
        var part=PolicyLibrary.excerpt(text,"实验室");
        assertTrue(part.contains("实验室"));assertTrue(part.length()<=242);
    }
}
