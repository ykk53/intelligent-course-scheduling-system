package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.icss.backend.modules.agent.task.TaskContracts.*;
import static com.icss.backend.modules.agent.task.TaskWorkflow.Type.*;
import static com.icss.backend.modules.agent.task.DialogPlanner.*;

class DialogExecutionTest {
    Input request(String text){return new Input("2027-2028-1",text,"","");}
    Candidate candidate(int gaps,int evening,int moved) {
        var before=new Metrics(Map.of(),Map.of(),0,5,20,300,100);
        var after=new Metrics(Map.of(),Map.of(),0,gaps,evening,300,100);
        return new Candidate("a","a","a",List.of(),List.of(),List.of(),List.of(),List.of(),List.of(),before,after,moved,0,
            Set.of(),Set.of(),Set.of(),Set.of(),"score","checked");
    }
    @ParameterizedTest @ValueSource(strings={"嗯","好","没问题","恢复","继续","就这样","先删掉再说","不要删除","确认","可以删除吗","提交","确认发布"})
    void noAmbiguousDeletion(String value){
        assertThrows(BusinessException.class,()->DialogConsent.require(value,Operation.Action.COURSE_DELETE));
    }
    @Test void confirmationBoundToOperation(){
        DialogConsent.require("好，按这个删除吧",Operation.Action.TEACHER_DELETE);
        assertThrows(BusinessException.class,()->DialogConsent.require("创建账号",Operation.Action.TEACHER_CREATE));
        assertThrows(BusinessException.class,()->DialogConsent.require("停用账号",Operation.Action.USER_UPDATE));
        DialogConsent.require("移回待排池",Operation.Action.POSITION_DELETE);
        DialogConsent.require("确认覆盖导入",Operation.Action.IMPORT);
        DialogConsent.require("请保存并发布",null);
        assertThrows(BusinessException.class,()->DialogConsent.require("保存",null));
        assertThrows(BusinessException.class,()->DialogConsent.require("确认发布",Operation.Action.IMPORT));
        assertThrows(BusinessException.class,()->DialogConsent.require("确认删除",Operation.Action.TEACHER_CREATE));
    }
    @Test void untrustedModelCannotDropNegationOrAddWrites(){
        var ops=new Proposal("trial",List.of(new Span(OPERATION,"删除课程"),new Span(TRIAL,"试排")),"");
        assertNotEquals("trial",validate(request("先不要删除课程，然后试排"),ops).route());
        assertNotEquals("trial",validate(request("先查询教学任务，然后试排"),ops).route());
        assertEquals("clarify",validate(request("查询高数"),new Proposal("operation",List.of(),"")).route());
        assertEquals("clarify",validate(request("继续"),new Proposal("answer",List.of(),"继续")).route());
        assertEquals("clarify",validate(new Input("x","姓李","登记教师","name"),new Proposal("answer",List.of(),"李四")).route());
    }
    @Test void composesOnlyOriginalSpans(){
        var req=request("先查询待排任务，接下来检查缺教师的教学任务，最后试排");
        var result=validate(req,new Proposal("trial",List.of(new Span(REPORT,"查询待排任务"),new Span(REPORT,"检查缺教师的教学任务"),new Span(TRIAL,"试排")),""));
        assertEquals("trial",result.route());
        assertEquals(3,TaskWorkflow.parse(result.goal(),Kind.TRIAL).steps.size());
    }
    @Test void policyProtectsOriginalRulesAndStopsAtPlateau(){
        var policy=TrialPolicy.parse("试排，尽量减少班级空挡，晚课不能增加，移动课块最多3个，周三下午禁排");
        assertEquals("周三下午禁排",policy.remaining());
        var base=candidate(3,19,2);
        assertFalse(policy.prefer(candidate(2,20,2),base,0,0));
        assertFalse(policy.prefer(candidate(0,18,3),base,0,0));
        assertFalse(policy.prefer(candidate(0,18,1),base,1,0));
        assertTrue(policy.prefer(candidate(0,18,1),base,0,0));
        assertTrue(policy.another(1,base,true));
        assertFalse(policy.another(1,base,false));
        assertFalse(policy.another(2,base,true));
        assertEquals(2,policy.violations(candidate(1,21,5)).size());
        assertEquals(1,TrialPolicy.parse("试排").budget());
    }
    @Test void compoundSearchNeverWeakensHardCap(){
        var p=TrialPolicy.parse("试排，空档最多2节，空档最多1节，晚课不增加，反复优化");
        assertEquals(3,p.budget());
        assertFalse(p.violations(candidate(2,23,5)).isEmpty());
        assertTrue(p.violations(candidate(1,20,5)).isEmpty());
        assertEquals("李老师周一晚课不增加",TrialPolicy.parse("试排，李老师周一晚课不增加").remaining());
    }
    @Test void groundedGroupingUsesIndependentFilters(){
        var rows=List.of(new ReportRow(7,"高数","",List.of("甲","乙"),true,false,2),
            new ReportRow(9,"英语","林老师",List.of("乙"),false,false,2));
        var pending=new TaskPlanner.Plan(Set.of(TaskPlanner.Filter.PENDING),TaskPlanner.Group.CLASS,"","","",true);
        var excluded=new TaskPlanner.Plan(Set.of(TaskPlanner.Filter.EXCLUDED),TaskPlanner.Group.COURSE,"","","",true);
        assertEquals(Map.of("甲",1,"乙",1),TaskPlanner.aggregate(rows,pending).counts());
        assertEquals(Map.of("英语",1),TaskPlanner.aggregate(rows,excluded).counts());
    }
    @Test void onlyTransientReadsAreRetried(){
        assertTrue(TaskRunner.retryable(new org.springframework.web.client.ResourceAccessException("timeout")));
        assertFalse(TaskRunner.retryable(new BusinessException(4002,"参排范围变化")));
        assertFalse(TaskRunner.retryable(new IllegalStateException()));
    }
    @Test void noCredentialsOrUnsupportedFieldsInMemory(){
        var draft=new DialogController.Draft("新增教师","operation",null,null,null,null,null,null,null,Operation.Action.TEACHER_CREATE,
            Map.of("password","not-a-real-value"),null,null,null,null);
        assertThrows(BusinessException.class,draft::check);
    }
}