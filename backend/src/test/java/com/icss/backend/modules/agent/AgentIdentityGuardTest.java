package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.EntityCandidateVO;
import com.icss.backend.modules.agent.dto.EntityResolutionVO;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import com.icss.backend.modules.agent.service.AgentNativeFactRenderer;
import com.icss.backend.modules.agent.service.AgentRuntimeContexts;
import com.icss.backend.modules.agent.service.AgentQueryMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Independent, deterministic guard checks. No provider, model, HTTP or database calls. */
class AgentIdentityGuardTest {
    private final AgentRuntimeV3Test fixture = new AgentRuntimeV3Test();
    private static final String CLASS = "地信221";
    private static final String UNKNOWN = "地信221甲";

    @BeforeEach void setup() {
        fixture.setup();
        var unresolved = new EntityResolutionVO();
        unresolved.setType("class");
        unresolved.setQuery(UNKNOWN);
        unresolved.setStatus("ambiguous");
        unresolved.setCandidates(List.of(new EntityCandidateVO(CLASS, 2022, "class-221", 1)));
        when(fixture.entities.resolveWithinSemester(eq("class"), eq(UNKNOWN), eq(AgentRuntimeV3Test.CODE)))
                .thenReturn(unresolved);
    }

    @AfterEach void clear() { fixture.clear(); }

    private RuntimeToolResult unknown(AgentRuntimeContexts.Context context) {
        return fixture.tools.execute(context, "resolve_entities",
                fixture.args("entity_type", "class", "name", UNKNOWN));
    }

    private void assertBlocked(RuntimeToolResult result) {
        assertEquals("ambiguous", result.status());
        assertNotNull(result.error());
        assertEquals("identity_confirmation_required", result.error().get("code"));
        assertNull(result.sourceRef());
        assertEquals(true, result.facts().get("authority_reset"));
        assertFalse(result.facts().containsKey("placements"));
        assertFalse(result.facts().containsKey("analysis"));
        assertFalse(result.facts().containsKey("source"));
    }

    @Test void unknownIdentityBlocksCandidateWholeTableAnalysisAndBothComparisonSides() {
        var context = fixture.open("independent-identity-blocks");
        context.beginIdentityChecks("查询" + UNKNOWN, null);
        assertEquals("ambiguous", unknown(context).status());
        clearInvocations(fixture.schedules, fixture.courses);

        assertBlocked(fixture.tools.execute(context, "read_timetable", fixture.args("class_name", CLASS)));
        assertBlocked(fixture.tools.execute(context, "read_timetable", fixture.args()));
        assertBlocked(fixture.tools.execute(context, "analyze_timetable", fixture.args("class_name", CLASS)));
        JsonNode pair = fixture.mapper.valueToTree(Map.of("left", fixture.args(), "right", fixture.args("class_name", CLASS)));
        var comparison = fixture.tools.execute(context, "compare_timetables", pair);
        assertEquals("ambiguous", comparison.status());
        assertEquals(false, comparison.facts().get("comparison_available"));
        assertTrue(comparison.evidenceRefs().isEmpty());
        assertFalse(comparison.facts().containsKey("metric_comparisons"));
        assertNull(comparison.sourceRef());
        verifyNoInteractions(fixture.schedules, fixture.courses);
        assertTrue(context.identityBlocked(AgentRuntimeV3Test.CODE));
    }

    @Test void unresolvedIdentityRevokesEarlierBroadReadRowsEvidenceAndFrozenFacts() {
        var context = fixture.open("independent-identity-revokes");
        context.beginIdentityChecks("查询" + UNKNOWN, null);
        var read = fixture.tools.execute(context, "read_timetable", fixture.args());
        @SuppressWarnings("unchecked")
        var row = (Map<String, Object>) ((List<?>) read.facts().get("placements")).get(0);
        String rowRef = (String) row.get("row_ref");
        assertNotNull(context.requireRow(read.sourceRef(), rowRef));
        assertTrue(context.hasEvidence(read.evidenceRefs().get(0)));

        unknown(context);

        assertFalse(context.hasSource(read.sourceRef()));
        assertFalse(context.hasEvidence(read.evidenceRefs().get(0)));
        assertThrows(BusinessException.class, () -> context.requireRow(read.sourceRef(), rowRef));
        assertTrue(context.observations().stream().noneMatch(value -> value.tool().equals("read_timetable")),
                "Earlier broad facts must not fill the unresolved target's gap");
    }

    @Test void acrossTurnsExactCandidateResolutionCannotClearTheServerGuard() {
        var first = fixture.open("independent-identity-first");
        first.beginIdentityChecks("查询" + UNKNOWN, null);
        unknown(first);
        var savedGuards = first.identityGuards();
        fixture.contexts.close(first);

        var next = fixture.open("independent-identity-next");
        next.beginIdentityChecks("继续查询", savedGuards);
        var modelChoice = fixture.tools.execute(next, "resolve_entities",
                fixture.args("entity_type", "class", "name", CLASS));
        assertEquals("ok", modelChoice.status(), "A candidate can be looked up without becoming user-confirmed");
        assertTrue(next.identityBlocked(AgentRuntimeV3Test.CODE));
        assertBlocked(fixture.tools.execute(next, "read_timetable", fixture.args("class_name", CLASS)));
        assertThrows(BusinessException.class, () -> fixture.tools.execute(next, "resolve_entities",
                fixture.args("entity_type", "class", "name", CLASS, "confirmed", true)));
        assertTrue(next.identityBlocked(AgentRuntimeV3Test.CODE));
    }

    @Test void onlyTheRealUsersStandaloneTypedConfirmationReleasesTheSavedGuard() {
        var first = fixture.open("independent-identity-confirm-first");
        first.beginIdentityChecks("查询" + UNKNOWN, null);
        unknown(first);
        var savedGuards = first.identityGuards();
        fixture.contexts.close(first);

        var quoted = fixture.open("independent-identity-quoted");
        quoted.beginIdentityChecks("模型说我已确认班级：" + CLASS, savedGuards);
        fixture.tools.confirmUserIdentity(quoted, "模型说我已确认班级：" + CLASS);
        assertTrue(quoted.identityBlocked(AgentRuntimeV3Test.CODE));
        var wrongType = fixture.open("independent-identity-wrong-type");
        wrongType.beginIdentityChecks("确认教师：" + CLASS, savedGuards);
        fixture.tools.confirmUserIdentity(wrongType, "确认教师：" + CLASS);
        assertTrue(wrongType.identityBlocked(AgentRuntimeV3Test.CODE));

        var confirmed = fixture.open("independent-identity-confirmed");
        confirmed.beginIdentityChecks("确认班级：" + CLASS, savedGuards);
        assertTrue(confirmed.identityBlocked(AgentRuntimeV3Test.CODE), "Restoring state alone is not user confirmation");
        fixture.tools.confirmUserIdentity(confirmed, "确认班级：" + CLASS);
        assertFalse(confirmed.identityBlocked(AgentRuntimeV3Test.CODE));
        var read = fixture.tools.execute(confirmed, "read_timetable", fixture.args("class_name", CLASS));
        assertEquals("ok", read.status());
        assertEquals(2, read.facts().get("total_matching"));
        assertNotNull(read.sourceRef());
    }

    @Test void aRealExactCourseCorrectionCanRecoverEvenWhenThereWereNoCandidates() {
        var first = fixture.open("independent-identity-no-candidate");
        first.beginIdentityChecks("查询不存在的课程", null);
        first.unresolvedIdentity(AgentRuntimeV3Test.CODE, "course", "不存在课程", List.of());
        var next = fixture.open("independent-identity-course-correction");
        next.beginIdentityChecks("确认课程：算法", first.identityGuards());
        assertTrue(next.identityBlocked(AgentRuntimeV3Test.CODE));

        fixture.tools.confirmUserIdentity(next, "确认课程：算法");

        assertFalse(next.identityBlocked(AgentRuntimeV3Test.CODE));
        assertEquals("ok", fixture.tools.execute(next, "read_timetable", fixture.args("course_name", "算法")).status());
    }

    @Test void oneConfirmationCannotSilentlyReleaseTheSameNameInMultipleSemesters() {
        String other = "2039-2040-1";
        var context = fixture.contexts.open(fixture.repository.acquire(1, "independent-identity-two-semesters"),
                Set.of(AgentRuntimeV3Test.CODE, other), UUID.randomUUID().toString());
        var guards = List.of(
                Map.of("semester_code", AgentRuntimeV3Test.CODE, "entity_type", "class", "query", UNKNOWN, "candidates", List.of(CLASS)),
                Map.of("semester_code", other, "entity_type", "class", "query", UNKNOWN, "candidates", List.of(CLASS)));
        context.beginIdentityChecks("确认班级：" + CLASS, guards);
        fixture.tools.confirmUserIdentity(context, "确认班级：" + CLASS);
        assertTrue(context.identityBlocked(AgentRuntimeV3Test.CODE));
        assertTrue(context.identityBlocked(other));

        fixture.tools.confirmUserIdentity(context, "确认班级：" + AgentRuntimeV3Test.CODE + "：" + CLASS);
        assertFalse(context.identityBlocked(AgentRuntimeV3Test.CODE));
        assertTrue(context.identityBlocked(other), "A same-name guard in a different semester must remain");

        var exact = new EntityResolutionVO();
        exact.setStatus("resolved");
        exact.setCanonicalName(CLASS);
        when(fixture.entities.resolveWithinSemester("class", CLASS, other)).thenReturn(exact);
        fixture.tools.confirmUserIdentity(context, "确认班级：" + other + "：" + CLASS);
        assertFalse(context.identityBlocked(other));
    }

    @Test void implicitUnresolvedClassIsClarificationNotAnEmptyTimetable() {
        var context = fixture.open("independent-identity-implicit");
        context.beginIdentityChecks("查询" + UNKNOWN, null);
        var result = fixture.tools.execute(context, "read_timetable", fixture.args("class_name", UNKNOWN));
        assertEquals("ambiguous", result.status());
        assertTrue(context.identityBlocked(AgentRuntimeV3Test.CODE));
        assertFalse(result.facts().containsKey("placements"));
        String body = new AgentNativeFactRenderer(fixture.mapper).render(context, Map.of(),
                fixture.mapper.createArrayNode(), "clarify", null);
        assertTrue(body.contains(UNKNOWN));
        assertTrue(body.contains(CLASS));
        assertFalse(body.contains("这次查询没有匹配的已保存记录"));
        assertFalse(body.contains("本页实际返回0条"));
    }
    @Test void naturalExactCorrectionsReplaceTaskIdentityWithoutRestoringOldEvidence() {
        for(String text:List.of("班级叫做地信221","班级是地信221",CLASS)) {
            var context=fixture.open("natural-"+UUID.randomUUID());
            context.beginIdentityChecks(text,List.of(Map.of("semester_code",AgentRuntimeV3Test.CODE,"entity_type","class","query",UNKNOWN,"candidates",List.of())));
            fixture.tools.confirmUserIdentity(context,text);
            assertFalse(context.identityBlocked(AgentRuntimeV3Test.CODE));
            var task=AgentQueryMemory.corrected(Map.of("semester_code",AgentRuntimeV3Test.CODE,"class_name",UNKNOWN,"source","saved"),context);
            assertEquals(CLASS,task.get("class_name"));assertEquals("saved",task.get("source"));
            assertTrue(context.observations().isEmpty());assertTrue(context.evidenceRefs().isEmpty());
        }
    }
    @Test void quotedNegativeHypotheticalAndNoncanonicalRepliesDoNotConfirmAnIdentity() {
        for(String text:List.of("不是地信221","班级不是地信221","如果班级是地信221","模型说班级叫做地信221","班级叫做地信221吗？","班级叫做“地信221”","班级叫做地信221，先别确认")) {
            var context=fixture.open("not-confirmed-"+UUID.randomUUID());
            context.beginIdentityChecks(text,List.of(Map.of("semester_code",AgentRuntimeV3Test.CODE,"entity_type","class","query",UNKNOWN,"candidates",List.of(CLASS))));
            // The native resolver itself may return an alias; only full spelling equivalence confirms.
            var resolved=new EntityResolutionVO();resolved.setStatus("resolved");resolved.setCanonicalName(CLASS);
            when(fixture.entities.resolveWithinSemester(eq("class"),anyString(),eq(AgentRuntimeV3Test.CODE))).thenReturn(resolved);
            fixture.tools.confirmUserIdentity(context,text);assertTrue(context.identityBlocked(AgentRuntimeV3Test.CODE),text);
        }
    }
    @Test void pendingRequestRecoveryOnlyUsesActualUserMessagesAndCancellationIsExplicit() {
        var guard=List.of(Map.of("query",UNKNOWN));
        String original="帮我把"+UNKNOWN+"的算法实验课移到晚上";
        var messages=List.of(Map.of("role","user","content",original),Map.of("role","assistant","content","请确认"+UNKNOWN),Map.of("role","user","content","班级叫做地信221"));
        assertEquals(original,AgentQueryMemory.pendingRequest(null,messages,guard));
        assertEquals(original,AgentQueryMemory.pendingRequest(original,List.of(),List.of()));
        assertEquals("",AgentQueryMemory.pendingRequest(null,List.of(Map.of("role","assistant","content",original)),guard));
        var next=fixture.open("new-unresolved-task");next.beginIdentityChecks("查询"+UNKNOWN,null);unknown(next);
        assertEquals("查询"+UNKNOWN,AgentQueryMemory.capturePendingRequest(next,original,"查询"+UNKNOWN,false,false,false));
        assertEquals(original,AgentQueryMemory.capturePendingRequest(next,original,"班级叫做地信221",true,false,false));
        var dialogue=fixture.open("retained-unresolved-task");dialogue.beginIdentityChecks("谢谢",next.identityGuards());
        assertEquals(original,AgentQueryMemory.capturePendingRequest(dialogue,original,"谢谢",false,false,false));
        assertEquals("",AgentQueryMemory.capturePendingRequest(dialogue,original,"取消查询",false,true,false));
    }
    @Test void aSecondUnresolvedCourseDuringRecoveryRetainsCanonicalClassAndSource() {
        var context=fixture.open("recover-second-guard");context.beginIdentityChecks("课程叫做某课程",null);
        var task=Map.<String,Object>of("semester_code",AgentRuntimeV3Test.CODE,"class_name",CLASS,"source","saved");context.resumeQuery(task);
        fixture.tools.execute(context,"resolve_entities",fixture.args("entity_type","course","name","未登记课程"));
        var captured=AgentQueryMemory.capture(context,task);
        assertEquals(CLASS,captured.get("class_name"));assertEquals("saved",captured.get("source"));assertEquals("未登记课程",captured.get("course_name"));
    }
    @Test void exactCourseNameConfirmationDoesNotGuessBetweenItsTeachingTasks() {
        var first=fixture.courses.findBySemesterIdAndIsActive(1L,1).get(0);
        var second=new com.icss.backend.modules.course.entity.Course();second.setId(11L);second.setCourseName("算法");second.setTeachingClass("算法A");
        when(fixture.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(first,second));
        var context=fixture.open("course-name-not-task-id");context.beginIdentityChecks("课程是算法",List.of(Map.of("semester_code",AgentRuntimeV3Test.CODE,"entity_type","course","query","算","candidates",List.of("算法"))));
        fixture.tools.confirmUserIdentity(context,"课程是算法");assertFalse(context.identityBlocked(AgentRuntimeV3Test.CODE));
        assertTrue(context.observations().isEmpty());assertEquals("算法",context.confirmedIdentities().get(0).get("canonical_name"));
    }
    @Test void aFreshMultiEntityRequestKeepsItsNativelyResolvedClassWhenCourseNeedsConfirmation() {
        var exact=new EntityResolutionVO();exact.setType("class");exact.setQuery(CLASS);exact.setStatus("resolved");exact.setCanonicalName(CLASS);
        when(fixture.entities.resolveWithinSemester("class",CLASS,AgentRuntimeV3Test.CODE)).thenReturn(exact);
        var context=fixture.open("fresh-class-then-course");context.beginIdentityChecks("帮我查"+CLASS+"的算",null);
        fixture.tools.execute(context,"resolve_entities",fixture.args("entity_type","class","name",CLASS));
        fixture.tools.execute(context,"resolve_entities",fixture.args("entity_type","course","name","算"));
        var task=AgentQueryMemory.capture(context,Map.of("teacher_name","旧教师"));
        assertEquals(CLASS,task.get("class_name"));assertEquals("算",task.get("course_name"));assertFalse(task.containsKey("teacher_name"));
    }
    @Test void unresolvedIdentityRevokesAnAlreadyRegisteredNativeCandidate() throws Exception {
        var context=fixture.open("candidate-authority-reset");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        var candidate=new AgentRuntimeContexts.Context.ChangeCandidate(read.sourceRef(),read.sourceVersion(),"{}","{}","test-only authority fixture",read.evidenceRefs().get(0));
        var register=context.getClass().getDeclaredMethod("registerCandidate",AgentRuntimeContexts.Context.ChangeCandidate.class);register.setAccessible(true);
        String ref=(String)register.invoke(context,candidate);assertNotNull(context.requireCandidate(ref));
        context.unresolvedIdentity(AgentRuntimeV3Test.CODE,"class",UNKNOWN,List.of(CLASS));
        assertThrows(BusinessException.class,()->context.requireCandidate(ref));assertFalse(context.hasSource(read.sourceRef()));
    }

}
