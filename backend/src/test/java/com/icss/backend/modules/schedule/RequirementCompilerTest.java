package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.icss.backend.modules.schedule.requirements.RequirementContracts.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.icss.backend.modules.schedule.solver.TimetableScorePolicy.*;

class RequirementCompilerTest {
    static final ScheduleRules TIME=ScheduleRules.defaults();
    static final List<Candidate> CANDIDATES=List.of(
            new Candidate("ALL",ScopeType.ALL,"","全部",Set.of(1L,2L),Set.of()),
            new Candidate("TEACHER:9",ScopeType.TEACHER,"李明","李明",Set.of(1L),Set.of()),
            new Candidate("CLASS:3",ScopeType.CLASS,"地信221","地信221",Set.of(1L,2L),Set.of(3L)),
            new Candidate("TASK:1",ScopeType.TASK,"高数","高数理论",Set.of(1L),Set.of()),
            new Candidate("TASK:2",ScopeType.TASK,"高数","高数实验",Set.of(2L),Set.of()));
    static Window friday(){return new Window(5,Part.AFTERNOON,null,null);}
    static Suggestion suggestion(String text,ScopeType scope,String object,Priority priority){return new Suggestion(Kind.PREFER_TIME,Direction.AVOID,scope,object,List.of(friday()),priority,null,text,"依据原文");}
    static Parsed parsed(Suggestion... rules){String source=String.join("；",Arrays.stream(rules).map(Suggestion::evidenceText).toList());return new Parsed(List.of(rules),List.of(),RequirementCompiler.fragments(source).stream().map(t->new Coverage(t,CoverageStatus.MAPPED,"")).toList());}
    static Compilation compile(List<EditableRule> rules){return RequirementCompiler.compile(rules,List.of(),CANDIDATES,List.of(),TIME);}
    @Test void missingImportanceDefaultsToSpecialWithIndependentNormalStrength() {
        String text="避开周五下午";var p=parsed(suggestion(text,ScopeType.ALL,"",null));
        var e=RequirementCompiler.editable(p,CANDIDATES,text).get(0);
        assertEquals(Priority.SPECIAL,e.priorityClass());assertEquals("SERVER_DEFAULT",e.priorityOrigin());assertEquals(Strength.NORMAL,e.weightStrength());
        var result=compile(List.of(e));assertTrue(result.issues().isEmpty());assertEquals(2,result.rules().rules().size());assertEquals(SPECIAL_REQUIREMENTS,result.rules().rules().get(0).level());
    }
    @Test void scopedFridayRegularStaysBelowTeacherPreferenceAndCanBeConvertedToMust() {
        String text="如果方便李明避开周五下午";var e=RequirementCompiler.editable(parsed(suggestion(text,ScopeType.TEACHER,"李明",Priority.REGULAR)),CANDIDATES,text).get(0);
        var r=compile(List.of(e)).rules().rules().get(0);assertEquals(FRIDAY,r.level());assertEquals(Kind.PREFER_TIME,r.kind());
        var updated=new EditableRule(e.id(),e.suggestion(),e.scopeRef(),Priority.MUST,null,e.windows(),"USER_EDIT",e.suggestedPriority());
        r=compile(List.of(updated)).rules().rules().get(0);assertEquals(Kind.FORBID_TIME,r.kind());assertEquals(-1,r.level());assertEquals(Priority.REGULAR,r.suggestedPriority());
    }
    @Test void sameNameTasksNeedSelectionWhileExactEntityCanBeExpanded() {
        String text="高数尽量避开周五下午";var e=RequirementCompiler.editable(parsed(suggestion(text,ScopeType.TASK,"高数",null)),CANDIDATES,text).get(0);
        assertNull(e.scopeRef());assertFalse(compile(List.of(e)).issues().isEmpty());
        var selected=new EditableRule(e.id(),e.suggestion(),"TASK:2",e.priorityClass(),e.weightStrength(),e.windows(),"USER_EDIT",e.suggestedPriority());
        assertEquals(Set.of(2L),compile(List.of(selected)).rules().rules().get(0).courseIds());
    }
    @Test void duplicateAndOverlappingEquivalentScopesNeverStackTimePoints() {
        String text="避开周五下午";var e=RequirementCompiler.editable(parsed(suggestion(text,ScopeType.ALL,"",Priority.SPECIAL)),CANDIDATES,text).get(0);
        var second=new EditableRule("r2",e.suggestion(),"TEACHER:9",e.priorityClass(),e.weightStrength(),e.windows(),e.priorityOrigin(),e.suggestedPriority());
        var result=compile(List.of(e,second));assertTrue(result.issues().isEmpty());assertEquals(2,result.rules().rules().size());
        assertTrue(result.rules().rules().stream().allMatch(r->r.weight()==4));
    }
    @Test void multipleAllowWindowsAreUnionWithinRuleAndIntersectionAcrossRules() {
        var suggestion=new Suggestion(Kind.ALLOW_TIME_ONLY,Direction.PREFER,ScopeType.ALL,"",List.of(friday()),Priority.MUST,null,"只能","禁止集合外");
        var a=new EditableRule("r1",suggestion,"ALL",Priority.MUST,null,List.of(friday(),new Window(4,Part.AFTERNOON,null,null)),"EXPLICIT_TEXT",Priority.MUST);
        var b=new EditableRule("r2",suggestion,"ALL",Priority.MUST,null,List.of(friday()),"EXPLICIT_TEXT",Priority.MUST);
        var r=compile(List.of(a,b));assertEquals(2,r.rules().rules().size());assertEquals(Set.of(cell(5,5),cell(5,6),cell(5,7),cell(5,8)),r.rules().rules().get(0).cells());
    }
    @Test void unsupportedMustAndConflictingPriorityCannotBeConfirmed() {
        var suggestion=new Suggestion(Kind.CONSECUTIVE,null,ScopeType.ALL,"",List.of(),Priority.MUST,null,"必须连排","必须");
        var e=new EditableRule("r1",suggestion,"ALL",Priority.MUST,null,List.of(),"EXPLICIT_TEXT",Priority.MUST);
        assertFalse(compile(List.of(e)).issues().isEmpty());
        var soft=RequirementCompiler.editable(parsed(suggestion("避开周五下午",ScopeType.ALL,"",null)),CANDIDATES,"避开周五下午").get(0);
        var conflict=new EditableRule("r2",soft.suggestion(),soft.scopeRef(),Priority.REGULAR,Strength.NORMAL,soft.windows(),"USER_EDIT",null);
        assertFalse(compile(List.of(soft,conflict)).issues().isEmpty());
    }
    @Test void rejectsOutOfRangeMissingCoverageAndArbitraryWeights() throws Exception {
        assertThrows(BusinessException.class,()->RequirementCompiler.cells(List.of(new Window(6,Part.ALL,null,null)),TIME));
        assertThrows(BusinessException.class,()->RequirementCompiler.cells(List.of(new Window(1,Part.PERIODS,1,19)),TIME));
        assertThrows(BusinessException.class,()->RequirementCompiler.editable(new Parsed(List.of(),List.of(),List.of()),CANDIDATES,"禁止周三下午"));
        var mapper=new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        assertThrows(Exception.class,()->mapper.readValue("{\"rules\":[],\"relaxations\":[],\"coverage\":[],\"weight\":999}",Parsed.class));
    }
    @Test void classAndTaskPreferencesMapBySemanticsAndRelaxationDoesNotCreateReverseGoal() {
        var s=new Suggestion(Kind.PREFER_TIME,Direction.PREFER,ScopeType.CLASS,"地信221",List.of(new Window(1,Part.MORNING,null,null)),Priority.REGULAR,null,"地信221尽量上午","一般");
        var e=RequirementCompiler.editable(parsed(s),CANDIDATES,"地信221尽量上午");assertEquals(PREFERENCE,compile(e).rules().rules().get(0).level());
        var result=RequirementCompiler.compile(List.of(),List.of(new Relaxation(Kind.DAILY_BALANCE,"LOWER","课量可以放宽")),CANDIDATES,List.of(),TIME);
        assertTrue(result.rules().rules().isEmpty());assertEquals(5,result.rules().overrides().getConstraintWeight("Balance class daily load").softScore(QUALITY));
    }
    @Test void unqualifiedDefaultCannotBeRaisedByModelAndRawSuggestionIsStillAuditable() {
        var s=new Suggestion(Kind.FORBID_TIME,Direction.AVOID,ScopeType.ALL,"",List.of(friday()),Priority.MUST,null,"避开周五下午","模型误判为禁排");
        var e=RequirementCompiler.editable(parsed(s),CANDIDATES,"避开周五下午").get(0);
        assertEquals(Priority.SPECIAL,e.priorityClass());assertEquals(Priority.MUST,e.suggestedPriority());assertEquals("SERVER_DEFAULT",e.priorityOrigin());
        assertEquals(Kind.PREFER_TIME,compile(List.of(e)).rules().rules().get(0).kind());
        var manual=RequirementCompiler.editable(parsed(s),CANDIDATES,"避开周五下午",true).get(0);assertEquals(Priority.MUST,manual.priorityClass(),"explicit manual choice remains user intent");
    }
    @Test void scopedCompoundAvoidanceIsSplitAcrossFixedRegularSemantics() {
        var s=new Suggestion(Kind.PREFER_TIME,Direction.AVOID,ScopeType.TEACHER,"李明",List.of(friday(),new Window(2,Part.EVENING,null,null)),Priority.REGULAR,null,"李明尽量避开周五下午和周二晚上","一般偏好");
        var edits=RequirementCompiler.editable(parsed(s),CANDIDATES,s.evidenceText());
        assertEquals(Set.of(FRIDAY,EVENING),compile(edits).rules().rules().stream().map(RequirementRule::level).collect(java.util.stream.Collectors.toSet()));
    }
    @Test void malformedNullScopeCannotBindAndOppositeEqualStrengthNeedsClarification() {
        var s=suggestion("避开周五下午",ScopeType.ALL,"",Priority.SPECIAL);var a=RequirementCompiler.editable(parsed(s),CANDIDATES,s.evidenceText()).get(0);
        var opposite=new Suggestion(Kind.PREFER_TIME,Direction.PREFER,ScopeType.ALL,"",List.of(friday()),Priority.SPECIAL,null,"安排周五下午","安排");
        var b=new EditableRule("r2",opposite,"ALL",Priority.SPECIAL,Strength.NORMAL,List.of(friday()),"USER_EDIT",Priority.SPECIAL);
        assertFalse(compile(List.of(a,b)).issues().isEmpty());
        b=new EditableRule("r2",opposite,"ALL",Priority.SPECIAL,Strength.FOCUS,List.of(friday()),"USER_EDIT",Priority.SPECIAL);
        assertTrue(compile(List.of(a,b)).issues().isEmpty(),"explicit finite strength resolves same-layer opposite goals");
        var nullScope=new EditableRule(a.id(),a.suggestion(),null,a.priorityClass(),a.weightStrength(),a.windows(),a.priorityOrigin(),a.suggestedPriority());
        assertFalse(compile(List.of(nullScope)).issues().isEmpty());
    }
}
