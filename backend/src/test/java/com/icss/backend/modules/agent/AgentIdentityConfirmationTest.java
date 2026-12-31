package com.icss.backend.modules.agent;

import com.icss.backend.modules.agent.service.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentIdentityConfirmationTest {
    final AgentRuntimeV3Test f=new AgentRuntimeV3Test();
    static final String CODE=AgentRuntimeV3Test.CODE;
    @BeforeEach void setup(){f.setup();}
    @AfterEach void clear(){f.clear();}
    Map<String,Object> guard(){return Map.of("semester_code",CODE,"entity_type","course","query","算","candidates",List.of("算法","算法"));}
    AgentRuntimeContexts.Context open(String session){var c=f.open(session);c.beginIdentityChecks("是的",List.of(guard()));return c;}
    Map<String,Object> previous(AgentRuntimeContexts.Context c,boolean binding){
        String answer=AgentReplyFacts.identityQuestion(c.identityGuards().get(0))+"\n\n也可以说“取消查询”或新建会话。";
        var state=new LinkedHashMap<String,Object>();state.put("next_step","confirm_identity");state.put("last_reply",answer);
        if(binding)state.put("identity_confirmation",AgentIdentityConfirmation.offered(c,answer,"confirm_identity"));return state;
    }
    List<Map<String,String>> recent(Map<String,Object> response){return List.of(Map.of("role","assistant","content",Objects.toString(response.get("last_reply"))));}
    @Test void yesConfirmsOnlyTheActualOfferedIdentityAndPreservesTheOriginalTask(){
        for(boolean bound:List.of(false,true)){
            var c=open("offered-"+bound);var previous=previous(c,bound);
            var task=Map.<String,Object>of("semester_code",CODE,"class_name","地信221","course_name","算","source","saved");
            f.tools.confirmUserIdentity(c,"是的",previous,recent(previous),task);
            assertTrue(c.identityGuards().isEmpty());assertEquals("算法",c.confirmedIdentities().get(0).get("canonical_name"));
            var corrected=AgentQueryMemory.corrected(task,c);assertEquals("地信221",corrected.get("class_name"));assertEquals("算法",corrected.get("course_name"));
            assertTrue(c.observations().isEmpty());assertTrue(c.evidenceRefs().isEmpty());
        }
    }
    @Test void ambiguousCandidateChoiceCannotBeSuppliedByABareYes(){
        var c=f.open("multiple-candidates");c.beginIdentityChecks("是的",List.of(Map.of("semester_code",CODE,"entity_type","course","query","算","candidates",List.of("算法","算法设计"))));
        var previous=previous(c,true);assertEquals(Map.of(),previous.get("identity_confirmation"));
        f.tools.confirmUserIdentity(c,"是的",previous,recent(previous),Map.of("semester_code",CODE));assertFalse(c.identityGuards().isEmpty());
        var multiple=f.open("multiple-questions");multiple.beginIdentityChecks("是的",List.of(guard(),Map.of("semester_code",CODE,"entity_type","class","query","221","candidates",List.of("地信221"))));
        assertTrue(AgentIdentityConfirmation.offered(multiple,"问题","confirm_identity").isEmpty());
    }
    @Test void unrelatedOldOrChangedQuestionDoesNotReleaseTheGuard(){
        for(String change:List.of("wrong_phase","history_changed","old_binding","no_question","no_history","wrong_semester")){
            var c=open(change);var previous=previous(c,true);var recent=recent(previous);var task=Map.<String,Object>of("semester_code",CODE);
            switch(change){
                case "wrong_phase"->previous.put("next_step","choose_slot");
                case "history_changed"->recent=List.of(Map.of("role","assistant","content","你要查时段吗？"));
                case "old_binding"->previous.put("identity_confirmation",Map.of("semester_code",CODE,"entity_type","course","query","算","canonical_name","别的课程"));
                case "no_question"->previous.put("last_reply","请重新输入完整名称");
                case "no_history"->recent=List.of();
                case "wrong_semester"->{previous.remove("identity_confirmation");task=Map.of("semester_code","2039-2040-1");}
            }
            f.tools.confirmUserIdentity(c,"是的",previous,recent,task);assertFalse(c.identityGuards().isEmpty(),change);
        }
    }
    @Test void noOrQuotedYesIsNotAffirmationAndNativeRegistrationMustStillExist(){
        for(String input:List.of("不是","我说过是的","是的但不是这个","是不是","别确认")){
            var c=open(input);var prior=previous(c,true);f.tools.confirmUserIdentity(c,input,prior,recent(prior),Map.of("semester_code",CODE));assertFalse(c.identityGuards().isEmpty(),input);
        }
        var c=open("registration-deleted");var prior=previous(c,true);when(f.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of());
        f.tools.confirmUserIdentity(c,"是的",prior,recent(prior),Map.of("semester_code",CODE));assertFalse(c.identityGuards().isEmpty());
    }
    @Test void sameRegisteredCourseNameAcrossTasksCanBeAffirmedWithoutChoosingATaskId(){
        var course=f.courses.findBySemesterIdAndIsActive(1L,1).get(0);var other=new com.icss.backend.modules.course.entity.Course();other.setId(11L);other.setCourseName("算法");other.setTeachingClass("算法A");
        when(f.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(course,other));
        var c=open("same-name-tasks");var prior=previous(c,true);f.tools.confirmUserIdentity(c,"是的",prior,recent(prior),Map.of("semester_code",CODE));
        assertTrue(c.identityGuards().isEmpty());assertEquals(Set.of("semester_code","entity_type","canonical_name"),c.confirmedIdentities().get(0).keySet());
        assertTrue(c.observations().isEmpty());
    }
    @Test void anotherQuestionOrFreeSuffixCannotShareABareAffirmationWithIdentityConfirmation(){
        for(String suffix:List.of("\n\n你还要查询晚间时段吗？","\n确认后是否执行调整？","。随后会直接改课表。")){
            var c=open("second-question-"+suffix.hashCode());var response=previous(c,false);
            response.put("last_reply",AgentReplyFacts.identityQuestion(c.identityGuards().get(0))+suffix);
            assertTrue(AgentIdentityConfirmation.offered(c,response.get("last_reply").toString(),"confirm_identity").isEmpty());
            f.tools.confirmUserIdentity(c,"是的",response,recent(response),Map.of("semester_code",CODE));assertFalse(c.identityGuards().isEmpty());
        }
    }
    @Test void observedLegacyReadContinuationCanMigrateButAnExtraQuestionCannot(){
        String suffix="确认后我就去查晚间可用的时段\n\n也可以说“取消查询”或新建会话。";
        var c=open("actual-legacy-tail");var prior=previous(c,false);prior.put("last_reply",AgentReplyFacts.identityQuestion(c.identityGuards().get(0))+suffix);
        f.tools.confirmUserIdentity(c,"是的",prior,recent(prior),Map.of("semester_code",CODE));assertTrue(c.identityGuards().isEmpty());
        var ambiguous=open("legacy-with-second-question");prior=previous(ambiguous,false);prior.put("last_reply",AgentReplyFacts.identityQuestion(ambiguous.identityGuards().get(0))+suffix+"你还要查别的班吗？");
        f.tools.confirmUserIdentity(ambiguous,"是的",prior,recent(prior),Map.of("semester_code",CODE));assertFalse(ambiguous.identityGuards().isEmpty());
    }
    @Test void confirmingANameFirstReadsItsTaskRangeInsteadOfAcceptingAnUntestedTaskId(){
        var c=f.open("course-group-before-task");c.resumeQuery(Map.of("semester_code",CODE,"class_name","地信221","course_name","算法"));
        assertFalse(c.resumedArguments(f.args("course_id",10)).hasNonNull("course_id"));
        f.tools.execute(c,"read_timetable",f.args("course_name","算法"));
        assertEquals(10,c.resumedArguments(f.args("course_id",10)).path("course_id").asInt());
        assertFalse(c.resumedArguments(f.args("course_id",999)).hasNonNull("course_id"));
    }
}
