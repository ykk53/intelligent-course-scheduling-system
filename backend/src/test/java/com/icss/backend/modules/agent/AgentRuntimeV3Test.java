package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.controller.AgentRuntimeToolController;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.provider.impl.LangchainAgentProviderClient;
import com.icss.backend.modules.agent.repository.AgentConversationRepository;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.dto.SemesterSettings;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.service.SemesterService;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import com.icss.backend.modules.schedule.optimization.OptimizationInputService;
import com.icss.backend.modules.schedule.optimization.ScheduleOptimizationService;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.HandlerMethod;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentRuntimeV3Test {
    final ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
    final AgentProperties properties=new AgentProperties();
    final MemoryRepositoryFixture repository=new MemoryRepositoryFixture();
    final AgentConversationMemoryService memory=new AgentConversationMemoryService(mapper,repository);
    final AgentRuntimeContexts contexts=new AgentRuntimeContexts(properties,repository);
    final SemesterRepository semesters=mock(SemesterRepository.class);
    final CourseRepository courses=mock(CourseRepository.class);
    final ScheduleService schedules=mock(ScheduleService.class);
    final EntityResolutionService entities=mock(EntityResolutionService.class);
    final ScheduleAnalysisService analysis=new ScheduleAnalysisService(null,null,null,null,null);
    final AgentReadTools tools=new AgentReadTools(semesters,courses,schedules,analysis,entities,mapper);
    static final String CODE="2038-2039-1", KEY="test-only-service-key-00000000000000000000";

    @BeforeEach void setup() {
        properties.setProvider("langchain");properties.getLangchain().setServiceKey(KEY);properties.getLangchain().setRuntimeProtocol("v3");
        var actor=new UserSession();actor.setUserId(1L);actor.setUsername("human");actor.setRoles(new HashSet<>(Set.of("USER")));AuthContext.set(actor);
        var semester=new Semester();semester.setId(1L);semester.setCode(CODE);when(semesters.findByCode(CODE)).thenReturn(Optional.of(semester));
        var course=new Course();course.setId(10L);course.setCourseName("算法");course.setTeacherName("张三");course.setClassGroup("地信221");
        when(courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(course));
        when(entities.resolveWithinSemester(anyString(),anyString(),eq(CODE))).thenAnswer(call->{var value=new EntityResolutionVO();value.setStatus("resolved");value.setCanonicalName(call.getArgument(1));return value;});
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of(row(1,1),row(2,4)));when(schedules.getScheduleBySemester(CODE)).thenReturn(saved);
    }
    @AfterEach void clear(){AuthContext.clear();}
    PlacementDTO row(long id,int start) {var row=new PlacementDTO();row.setId(id);row.setCourseId(10L);row.setClassName("地信221");row.setDay("周一");row.setStartUnit(start);row.setSpan(1);return row;}
    JsonNode args(Object... pairs) {Map<String,Object> value=new LinkedHashMap<>();value.put("semester_code",CODE);for(int i=0;i<pairs.length;i+=2)value.put((String)pairs[i],pairs[i+1]);return mapper.valueToTree(value);}
    AgentRuntimeContexts.Context open(String session) {return contexts.open(repository.acquire(1,session),Set.of(CODE),UUID.randomUUID().toString());}

    @Test void internalAuthenticationRequiresBothServiceIdentityAndActiveBoundRequest() {
        var context=open("auth");
        assertThrows(BusinessException.class,()->contexts.authenticate("wrong",context.ref));
        assertThrows(BusinessException.class,()->contexts.authenticate(KEY,"forged"));
        AuthContext.get().getRoles().add("ADMIN");
        assertEquals(Set.of("USER"),contexts.authenticate(KEY,context.ref).getRoles());
        contexts.close(context);assertThrows(BusinessException.class,()->contexts.authenticate(KEY,context.ref));
    }
    @Test void resetAndLeaseReplacementFenceOutstandingToolRequests() {
        var context=open("reset");repository.reset(1,"reset",()->{});
        assertThrows(BusinessException.class,()->contexts.require(context.ref));
    }
    @Test void missingServiceKeyCannotCreateToolAuthority() {
        properties.getLangchain().setServiceKey("");
        assertThrows(BusinessException.class,()->open("missing-key"));
    }
    @Test void onlyDedicatedHandlerUsesServiceAuthenticationAndRestoresTheHumanIdentity() throws Exception {
        var context=open("handler");var tokens=mock(JwtTokenService.class);var interceptor=new AuthInterceptor(tokens,contexts);
        var controller=new AgentRuntimeToolController(contexts,tools);
        var handler=new HandlerMethod(controller,AgentRuntimeToolController.class.getMethod("read",String.class,String.class,AgentRuntimeToolController.ToolRequest.class));
        var request=new MockHttpServletRequest("POST","/api/agent/runtime/tools/read_timetable");
        request.addHeader("X-Agent-Service-Key",KEY);request.addHeader("X-Agent-Tool-Context",context.ref);AuthContext.clear();
        assertTrue(interceptor.preHandle(request,new MockHttpServletResponse(),handler));assertEquals(1L,AuthContext.get().getUserId());
        verifyNoInteractions(tokens);
        assertThrows(BusinessException.class,()->interceptor.preHandle(request,new MockHttpServletResponse(),new Object()));
        interceptor.afterCompletion(request,new MockHttpServletResponse(),handler,null);assertNull(AuthContext.get());
    }
    @Test void toolsRejectInjectedIdentityUnknownKeysAndOutOfScopeSemester() {
        var context=open("scope");
        assertThrows(BusinessException.class,()->tools.execute(context,"read_timetable",args("actor_id",99)));
        assertThrows(BusinessException.class,()->tools.execute(context,"read_timetable",args("semester_code","2098-2099-1")));
        assertThrows(BusinessException.class,()->tools.execute(context,"force_update",args()));
        assertThrows(BusinessException.class,()->tools.execute(context,"read_timetable",args("source","draft")));
        verifyNoInteractions(schedules);
    }
    @Test void optimizationScopeBindsModeForThisTurnAndReReadsWhenUserSwitches() {
        var optimization=mock(ScheduleOptimizationService.class);
        when(optimization.enabled()).thenReturn(true);
        var inputs=mock(OptimizationInputService.class);
        var snapshot=mock(Snapshot.class);
        when(snapshot.baselines()).thenReturn(new Baselines(List.of(),List.of(row(1,1)),List.of(),List.of(),null,false,""));
        when(snapshot.catalog()).thenReturn(List.of(
                new TaskFact(10,null,"算法",null,null,null,null,null,false,1,Map.of("地信221",1L),"1-16"),
                new TaskFact(11,null,"操作系统",null,null,null,null,null,false,1,Map.of("地信221",1L),"1-16")));
        when(inputs.capture(any(),any())).thenReturn(snapshot);
        var tx=mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(null));
        var hashes=mock(RequirementContextService.class);
        when(hashes.hash(any())).thenReturn("scope-version");
        var optimizationTools=new AgentOptimizationTools(optimization,inputs,semesters,tx,mapper,hashes);
        String session="change-optimization-goal";
        var lease=repository.acquire(1,session);
        var first=contexts.open(lease,Set.of(CODE),UUID.randomUUID().toString(),UUID.randomUUID().toString(),CODE);
        first.beginIdentityChecks("把已排课分匀",null);
        var balanceArgs=args("class_name","地信221","mode","BALANCE");
        var insertArgs=args("class_name","地信221","mode","INSERT");

        var balanced=optimizationTools.execute(first,"read_optimization_scope",balanceArgs);
        assertEquals("BALANCE",balanced.facts().get("mode"));
        assertEquals("prepare",balanced.facts().get("optimization_next"));
        assertEquals(1,mapper.valueToTree(balanced.facts()).path("tasks").size());
        assertFalse(balanced.facts().containsKey("pending_task_count"));
        assertThrows(BusinessException.class,()->optimizationTools.execute(first,"prepare_schedule_optimization",insertArgs));
        assertThrows(BusinessException.class,()->optimizationTools.execute(first,"read_optimization_scope",insertArgs));
        verify(optimization,never()).prepare(any());

        contexts.close(first);
        var next=contexts.open(lease,Set.of(CODE),UUID.randomUUID().toString(),UUID.randomUUID().toString(),CODE);
        next.beginIdentityChecks("改成给待排的操作系统找位置",null);
        var inserted=optimizationTools.execute(next,"read_optimization_scope",insertArgs);
        assertEquals("INSERT",inserted.facts().get("mode"));
        assertEquals(1,inserted.facts().get("pending_task_count"));
        assertEquals(2,mapper.valueToTree(inserted.facts()).path("tasks").size());
    }
    @Test void paginationDoesNotLimitAnalysisAndBothOperationsUseTheSameSnapshot() {
        var context=open("pages");var read=tools.execute(context,"read_timetable",args("class_name","地信221","limit",1));
        assertTrue(read.truncated());assertEquals(1,read.nextCursor());assertEquals(2,read.facts().get("total_matching"));
        var analyzed=tools.execute(context,"analyze_timetable",args("class_name","地信221","source_ref",read.sourceRef(),"limit",1));
        assertEquals(read.sourceRef(),analyzed.sourceRef());assertEquals(read.sourceVersion(),analyzed.sourceVersion());
        var metrics=(JsonNode)analyzed.facts().get("analysis");assertEquals(2,metrics.path("itemCount").asInt());assertEquals(2,metrics.path("topClasses").get(0).path("gapCount").asInt());
        assertFalse(metrics.has("issues"));
        assertTrue(context.hasEvidence(analyzed.evidenceRefs().get(0)));
    }
    @Test void taskTypeComesFromNativeTeachingClassAndChangingItInvalidatesTheSource() {
        var context=open("native-task-type");var course=courses.findBySemesterIdAndIsActive(1L,1).get(0);course.setTeachingClass("算法-241A");
        var read=tools.execute(context,"read_timetable",args());
        var facts=mapper.valueToTree(read.facts());
        assertEquals("experimental_practical",facts.path("placements").get(0).path("task_type").asText());
        assertEquals("算法-241A",facts.path("course_overview").get(0).path("teaching_class").asText());
        course.setTeachingClass("算法-241");
        assertEquals("stale",tools.execute(context,"read_timetable",args("source_ref",read.sourceRef())).status());
    }
    @Test void rowBudgetCapsOversizedPagesWithoutLosingCompleteNativeStatistics() {
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(java.util.stream.LongStream.rangeClosed(1,26).mapToObj(id->row(id,1)).toList());
        when(schedules.getScheduleBySemester(CODE)).thenReturn(saved);
        var read=tools.execute(open("bounded-page"),"read_timetable",args("limit",100));var facts=mapper.valueToTree(read.facts());
        assertEquals(12,facts.path("placements").size());assertEquals(12,read.nextCursor());assertTrue(read.truncated());
        assertEquals(26,facts.path("total_matching").asInt());assertEquals(26,facts.path("analysis").path("itemCount").asInt());
    }
    @Test void dataOrRulesChangingMakesOldSourcesStaleWithoutReturningNewFacts() {
        for(boolean rulesChange:List.of(false,true)) {
            var context=open("stale-"+rulesChange);var read=tools.execute(context,"read_timetable",args());
            var changed=new ScheduleResultVO();changed.setPlacements(rulesChange?List.of(row(1,1),row(2,4)):List.of(row(1,2)));
            changed.setRules(rulesChange?new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),false,false,1L):ScheduleRules.defaults());
            when(schedules.getScheduleBySemester(CODE)).thenReturn(changed);
            var result=tools.execute(context,"analyze_timetable",args("source_ref",read.sourceRef()));
            assertEquals("stale",result.status());assertTrue(result.facts().isEmpty());assertTrue(result.evidenceRefs().isEmpty());
            assertFalse(context.hasSource(read.sourceRef()));assertFalse(context.hasEvidence(read.evidenceRefs().get(0)));
            var original=new ScheduleResultVO();original.setPlacements(List.of(row(1,1),row(2,4)));original.setRules(ScheduleRules.defaults());when(schedules.getScheduleBySemester(CODE)).thenReturn(original);
        }
    }
    @Test void dailyMetricsKeepDayCountsSeparateFromWeeklyTotals() {
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.legacy());
        var monday=row(1,1);monday.setSpan(2);
        var fridayFirst=row(2,5);fridayFirst.setDay("周五");fridayFirst.setSpan(2);
        var fridaySecond=row(3,7);fridaySecond.setDay("周五");fridaySecond.setSpan(2);
        saved.setPlacements(List.of(monday,fridayFirst,fridaySecond));when(schedules.getScheduleBySemester(CODE)).thenReturn(saved);
        var result=tools.execute(open("daily"),"analyze_timetable",args("class_name","地信221"));
        var metrics=(JsonNode)result.facts().get("analysis");
        assertEquals(3,metrics.path("itemCount").asInt());
        assertEquals(1,metrics.path("dailyLoads").get(0).path("classBlockCount").asInt());
        assertEquals(2,metrics.path("dailyLoads").get(4).path("classBlockCount").asInt());
        assertEquals(4,metrics.path("dailyLoads").get(4).path("classPeriodCount").asInt());
        assertEquals(0,metrics.path("dailyLoads").get(2).path("classBlockCount").asInt());
        var dayOnly=tools.execute(open("daily-filter"),"analyze_timetable",args("class_name","地信221","day",3));
        var dayMetrics=(JsonNode)dayOnly.facts().get("analysis");
        assertEquals(1,dayMetrics.path("dailyLoads").size());assertEquals(3,dayMetrics.path("dailyLoads").get(0).path("day").asInt());
    }
    @Test void nonexistentOrAmbiguousEntityCannotFallBackToWholeSemester() {
        var context=open("entity");var resolution=new EntityResolutionVO();resolution.setStatus("not_found");
        when(entities.resolveWithinSemester("class","不存在",CODE)).thenReturn(resolution);
        assertEquals("empty",tools.execute(context,"analyze_timetable",args("class_name","不存在")).status());
        resolution.setStatus("ambiguous");assertEquals("ambiguous",tools.execute(context,"read_timetable",args("class_name","不存在")).status());
        verifyNoInteractions(schedules);
    }
    @Test void omittedSourceRefCannotMixDifferentVersionsAcrossFilters() {
        var context=open("implicit-source");var old=tools.execute(context,"read_timetable",args());
        var changed=new ScheduleResultVO();changed.setRules(ScheduleRules.defaults());changed.setPlacements(List.of(row(1,2)));
        when(schedules.getScheduleBySemester(CODE)).thenReturn(changed);
        assertEquals("stale",tools.execute(context,"analyze_timetable",args("class_name","地信221")).status());
        assertFalse(context.hasEvidence(old.evidenceRefs().get(0)));
        var fresh=tools.execute(context,"read_timetable",args());assertEquals("ok",fresh.status());
        assertNotEquals(old.sourceVersion(),fresh.sourceVersion());
    }
    @Test void unknownSourceAndChangedScopeAreRejected() {
        var context=open("source");var read=tools.execute(context,"read_timetable",args());
        assertThrows(BusinessException.class,()->tools.execute(context,"analyze_timetable",args("source_ref","source:forged")));
        assertThrows(BusinessException.class,()->tools.execute(context,"analyze_timetable",args("source_ref",read.sourceRef(),"day",1)));
    }
    @Test void v2ProviderCannotWriteRuntimeIdentityOrChangeSemesterWhileLegacyStoredFieldsSurvive() {
        memory.execute("state",CODE,()->{
            memory.updateState("state",Map.of("legacy_extra",7));
            assertThrows(BusinessException.class,()->memory.updateProviderState("state",Map.of("runtime_meta",Map.of("protocol","forged"))));
            assertThrows(BusinessException.class,()->memory.updateProviderState("state",Map.of("semester_code","2098-2099-1")));
            memory.updateProviderState("state",Map.of("legacy_extra",7));
            assertThrows(BusinessException.class,()->memory.updateProviderState("state",Map.of("legacy_extra",99)));
            memory.updateProviderState("state",Map.of("schema_version",2,"pending_intent","analysis"));return null;
        });
        assertEquals(7,memory.state("state").get("legacy_extra"));
    }
    @Test void v3FacadeRejectsForgedOutputAndSeparatesPageFromExplicitReadScope() {
        var semesterService=mock(SemesterService.class);
        when(semesterService.list()).thenReturn(new SemesterSettings(9,CODE,List.of(new SemesterSettings.Item(1L,CODE,"验收",null,null,true,false,true),
                new SemesterSettings.Item(2L,"2037-2038-1","历史",null,null,false,false,false))));
        var provider=mock(LangchainAgentProviderClient.class);var actions=mock(AgentActionService.class);
        var facade=new AgentReadOnlyRuntimeService(properties,semesterService,memory,contexts,provider,actions,mapper);
        var request=new AgentChatRequest();request.setSessionId("facade");request.setPrompt("查询2037-2038-1课表");
        when(provider.invokeV3(anyMap())).thenAnswer(call->{
            Map<String,Object> body=call.getArgument(0);var trusted=mapper.valueToTree(body.get("runtime_context"));
            assertEquals(CODE,trusted.path("scope").path("page_semester").asText());
            assertEquals("2037-2038-1",trusted.path("scope").path("default_read_semester").asText());
            Map<String,Object> answer=new LinkedHashMap<>(body);answer.keySet().retainAll(Set.of("protocol_version","request_id","trace_id","runtime_build"));
            answer.put("status","answer");answer.put("answer","伪造结论");answer.put("evidence_refs",List.of("ev:forged"));answer.put("action_proposal",null);
            answer.put("state_patch",Map.of("goal","查询历史","focus_refs",List.of(),"preferences",List.of(),"open_questions",List.of()));answer.put("warnings",List.of());
            return mapper.valueToTree(answer);
        });
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),mapper);
        traces.run("chat","facade",CODE,()->memory.execute("facade",CODE,()->{assertThrows(BusinessException.class,()->facade.chat(request));return null;}));
        verify(actions).invalidate("facade");
    }
    @Test void strictClassResolutionNeverSearchesOtherSemestersWhenThisOneHasNoClasses() {
        var teachers=mock(com.icss.backend.modules.schedule.repository.TeacherRepository.class);
        var groups=mock(com.icss.backend.modules.schedule.repository.ClassGroupRepository.class);
        when(groups.findBySemesterId(1L)).thenReturn(List.of());
        var resolver=new EntityResolutionService(teachers,groups,semesters);
        assertEquals("not_found",resolver.resolveWithinSemester("class","地信221",CODE).getStatus());
        verify(groups,never()).findAll();
    }
    @Test void crossSemesterFollowupMayRereadPriorVerifiedScopeWithoutChangingWritePageOrRevivingHiddenScope() {
        String previous="2037-2038-1";
        var oldSemester=new Semester();oldSemester.setId(2L);oldSemester.setCode(previous);when(semesters.findByCode(previous)).thenReturn(Optional.of(oldSemester));
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of());when(schedules.getScheduleBySemester(previous)).thenReturn(saved);
        var semesterService=mock(SemesterService.class);var turn=new java.util.concurrent.atomic.AtomicInteger();
        when(semesterService.list()).thenAnswer(ignored->new SemesterSettings(1,CODE,List.of(
                new SemesterSettings.Item(1L,CODE,"当前",null,null,true,false,true),
                new SemesterSettings.Item(2L,previous,"历史",null,null,false,turn.get()>=2,true))));
        var provider=mock(LangchainAgentProviderClient.class);var actions=mock(AgentActionService.class);
        var facade=new AgentReadOnlyRuntimeService(properties,semesterService,memory,contexts,provider,actions,mapper);
        when(provider.invokeV3(anyMap())).thenAnswer(invocation->{
            Map<String,Object> body=invocation.getArgument(0);var context=contexts.require((String)body.get("tool_context_ref"));
            int index=turn.incrementAndGet();assertEquals(CODE,context.writeSemester);
            assertEquals(index<3,context.semesters.contains(previous));
            List<String> evidence;
            if(index<3)evidence=tools.execute(context,"read_timetable",mapper.valueToTree(Map.of("semester_code",previous))).evidenceRefs();
            else evidence=List.of(mapper.valueToTree(body.get("runtime_context")).path("evidence_refs").get(0).asText());
            Map<String,Object> result=new LinkedHashMap<>();
            for(String key:List.of("protocol_version","request_id","trace_id","runtime_build"))result.put(key,body.get(key));
            result.put("status","answer");result.put("answer",index<3?"已重新查询历史课表":"历史学期已不可读");
            result.put("evidence_refs",evidence);result.put("action_proposal",null);
            result.put("state_patch",Map.of("goal","查询历史","focus_refs",List.of(),"preferences",List.of(),"open_questions",List.of()));
            result.put("warnings",List.of());result.put("model","test");result.put("usage",Map.of("model_calls",1,"tool_calls",index<3?1:0,"input_tokens",1,"output_tokens",1));
            return mapper.valueToTree(result);
        });
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),mapper);
        for(int index=0;index<3;index++) {
            var request=new AgentChatRequest();request.setSessionId("prior-scope");request.setPrompt(index==0?"查询"+previous+"课表":"继续说明刚才的历史查询");
            traces.run("chat",request.getSessionId(),CODE,()->memory.execute(request.getSessionId(),CODE,()->{
                var response=facade.chat(request);memory.updateState(request.getSessionId(),response.getStateUpdate());return response;
            }));
        }
        assertEquals(CODE,memory.state("prior-scope").get("semester_code"));
    }
    @Test void toolAndEvidenceBudgetsAreBounded() {
        var context=open("budget");for(int i=0;i<8;i++)context.countRead("read_timetable");
        assertThrows(BusinessException.class,()->context.countRead("read_timetable"));
        for(int i=0;i<24;i++)context.register(Map.of("kind","test"));
        assertThrows(BusinessException.class,()->context.register(Map.of("kind","test")));
    }
    static class AdminOnlyInternal {
        @InternalServiceEndpoint @RequireRole({"ADMIN"}) public void read() { }
    }
    @Test void serviceAuthenticationDoesNotBypassTheHumanRoleRequirement() throws Exception {
        var context=open("role");var interceptor=new AuthInterceptor(mock(JwtTokenService.class),contexts);
        var request=new MockHttpServletRequest("POST","/api/agent/runtime/tools/example");
        request.addHeader("X-Agent-Service-Key",KEY);request.addHeader("X-Agent-Tool-Context",context.ref);
        var handler=new HandlerMethod(new AdminOnlyInternal(),AdminOnlyInternal.class.getMethod("read"));
        assertEquals(4030,assertThrows(BusinessException.class,()->interceptor.preHandle(request,new MockHttpServletResponse(),handler)).getCode());
    }
    @Test void chatRendersMarkdownButDoesNotRenderExecutableModelHtmlOrJavascriptLinks() {
        var runtime=mock(AgentReadOnlyRuntimeService.class);when(runtime.enabled()).thenReturn(true);
        var answer=new AgentChatResponse();answer.setRuntimeStatus("answer");answer.setAnswer("**已保存课表**\n\n<img src=x onerror=alert(1)>\n\n[链接](javascript:alert)\n\n[正常链接](https://example.com)\n\n![远程图片](https://example.com/pixel)\n\n![引用图片][image]\n\n[image]: https://example.com/pixel2");
        when(runtime.chat(any())).thenReturn(answer);
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),mapper);
        var service=new com.icss.backend.modules.agent.service.impl.AgentServiceImpl(properties,List.of(),null,null,memory,null,null,null,traces,runtime);
        var request=new AgentChatRequest();request.setPrompt("查课表");request.setSessionId("safe-html");request.setInputs(Map.of("semesterCode",CODE));
        var response=service.chat(request);
        assertTrue(response.getAnswerHtml().contains("<strong>已保存课表</strong>"));
        assertFalse(response.getAnswerHtml().contains("<img"));assertFalse(response.getAnswerHtml().contains("href=\"javascript:"));
        assertTrue(response.getAnswerHtml().contains("href=\"https://example.com\""));
        assertFalse(response.getAnswerHtml().contains("https://example.com/pixel"));
    }
}
