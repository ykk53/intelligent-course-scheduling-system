package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.provider.impl.LangchainAgentProviderClient;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.report.dto.SemesterSettings;
import com.icss.backend.modules.report.service.SemesterService;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.ScheduleDraftService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentNativeFactRendererTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    AgentNativeFactRenderer renderer;
    @BeforeEach void setup(){fixture.setup();renderer=new AgentNativeFactRenderer(fixture.mapper);}
    @AfterEach void clear(){fixture.clear();}
    JsonNode advice(String ref,String metric,String direction){return fixture.mapper.valueToTree(List.of(Map.of("kind","prefer_metric","evidence_ref",ref,"metric",metric,"direction",direction)));}
    String render(AgentRuntimeContexts.Context context,JsonNode advice){return renderer.render(context,Map.of(),advice,"answer",null);}
    String suggestions(String body){int at=body.indexOf("**建议与假设");return at<0?"":body.substring(at);}

    @Test void explicitlyRequestedCapabilitiesAreOnlyRenderedOnce() {
        var body=renderer.render(fixture.open("one-capabilities-section"),Map.of(),fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.valueToTree(List.of("capabilities")));
        assertEquals(1,body.split("可读取服务器已保存课表",-1).length-1);
    }

    @Test void nativeSnapshotsAndReturnedCopiesCannotBeMutatedIntoNewFacts() {
        var context=fixture.open("frozen");var result=fixture.tools.execute(context,"read_timetable",fixture.args());
        var placements=(List<?>)result.facts().get("placements");
        @SuppressWarnings("unchecked") var first=(Map<String,Object>)placements.get(0);first.put("course_name","伪造课程");
        var copy=context.observations().get(0).result();((ObjectNode)copy.path("facts").path("placements").get(0)).put("course_name","篡改副本");
        String body=render(context,fixture.mapper.createArrayNode());
        assertTrue(body.contains("算法"));assertFalse(body.contains("伪造课程"));assertFalse(body.contains("篡改副本"));
    }
    @Test void sourceInvalidationRemovesItsSnapshotFromFactsAndAdvice() {
        var context=fixture.open("invalidate-facts");fixture.tools.execute(context,"read_timetable",fixture.args());
        assertTrue(render(context,fixture.mapper.createArrayNode()).contains("算法"));
        context.invalidateDomain(AgentRuntimeV3Test.CODE+":saved");
        assertFalse(render(context,fixture.mapper.createArrayNode()).contains("算法"));
        assertTrue(context.observations().isEmpty());
    }
    @Test void partialPagesNeverBecomeFullTimetableStatistics() {
        var context=fixture.open("page-facts");fixture.tools.execute(context,"read_timetable",fixture.args("limit",1));
        String body=render(context,fixture.mapper.createArrayNode());
        assertTrue(body.contains("匹配2条；本页实际返回1条，仍有后续页"));assertFalse(body.contains("整周上课日"));
    }
    @Test void aReadCarriesSameSnapshotStatisticsIndependentOfPageSizeAndToolChoice() {
        var tools=comparisons(false);var context=fixture.open("read-statistics");
        var result=tools.execute(context,"read_timetable",fixture.args("day",5,"limit",1));
        assertTrue(result.truncated());assertEquals(1,fixture.mapper.valueToTree(result.facts()).path("placements").size());
        String body=render(context,fixture.mapper.createArrayNode());
        assertTrue(body.contains("完整匹配范围的原生统计：2个班级课块，合计4课时"));
        assertTrue(body.contains("上午：覆盖1个班级课块，1课时"));assertTrue(body.contains("下午：覆盖2个班级课块，3课时"));
    }
    private AgentReadTools comparisons(boolean tie) {
        fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow().setNeedsSchedule(1);
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.legacy());
        var first=fixture.row(1,1);first.setSpan(2);
        var second=fixture.row(2,5);second.setSpan(2);second.setDay("周五");
        var third=fixture.row(3,7);third.setSpan(2);third.setDay("周五");
        var original=List.of(first,second,third);saved.setPlacements(original);when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var tuesday=fixture.row(4,1);tuesday.setSpan(2);tuesday.setDay("周二");
        var wednesday=fixture.row(5,1);wednesday.setSpan(2);wednesday.setDay("周三");
        var drafts=mock(ScheduleDraftService.class);
        when(drafts.detail(AgentRuntimeV3Test.CODE,2)).thenReturn(new ScheduleDraftVO(2,"连续三天",1,null,3,true,null,
                tie?original:List.of(first,tuesday,wednesday),ScheduleRules.legacy(),null,12L,List.of(10L),List.of(),null));
        return new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts);
    }
    JsonNode pair(int leftDay,int rightDay){return fixture.mapper.valueToTree(Map.of(
            "left",fixture.args("class_name","地信221","day",leftDay),
            "right",fixture.args("class_name","地信221","day",rightDay,"source","draft","draft_slot",2)));}
    @Test void metricWinnerIsCalculatedFromTheActualComparisonNotModelClaims() {
        var tools=comparisons(false);var context=fixture.open("winner");var result=tools.execute(context,"compare_timetables",pair(0,0));
        String body=render(context,advice(result.evidenceRefs().get(2),"longest_free_weekday_run","maximize"));
        assertTrue(suggestions(body).contains("已保存课表"));assertTrue(suggestions(body).contains("符合该单项偏好"));
        assertFalse(suggestions(body).contains("连续三天"));
        String forged=render(context,advice(result.evidenceRefs().get(0),"longest_free_weekday_run","maximize"));
        assertTrue(suggestions(forged).isEmpty(),"A side read is not a paired comparison proof");
    }
    @Test void tiesDoNotInventAWinner() {
        var context=fixture.open("tie");var result=comparisons(true).execute(context,"compare_timetables",pair(0,0));
        String body=suggestions(render(context,advice(result.evidenceRefs().get(2),"class_periods","minimize")));
        assertTrue(body.contains("不能据此选出"));assertFalse(body.contains("符合该单项偏好；"));
    }
    @Test void differentDayScopesAndUnavailableMetricsCannotSupportAdvice() {
        var context=fixture.open("different");var result=comparisons(false).execute(context,"compare_timetables",pair(5,0));
        assertTrue(suggestions(render(context,advice(result.evidenceRefs().get(2),"class_periods","minimize"))).isEmpty());
        assertTrue(suggestions(render(context,advice(result.evidenceRefs().get(2),"not-a-real-metric","maximize"))).isEmpty());
    }
    @Test void previewAdviceUsesOnlyTheFinalServerPendingState() {
        var context=fixture.open("pending-facts");var advice=fixture.mapper.valueToTree(List.of(Map.of("kind","review_preview")));
        assertTrue(suggestions(render(context,advice)).isEmpty());
        String body=renderer.render(context,Map.of(),advice,"proposal",Map.of("actionId","owned","summary","原生周一到周四预览"));
        assertTrue(body.contains("原生周一到周四预览"));assertTrue(body.contains("尚未执行"));assertTrue(suggestions(body).contains("是否执行由你决定"));
    }
    @Test void modelAnswerWarningsAndDiscussionNeverBecomeTheUserBodyOrSavedHistory() {
        var semesters=mock(SemesterService.class);when(semesters.list()).thenReturn(new SemesterSettings(1,AgentRuntimeV3Test.CODE,List.of(
                new SemesterSettings.Item(1L,AgentRuntimeV3Test.CODE,"当前",null,null,true,false,true))));
        var provider=mock(LangchainAgentProviderClient.class);var actions=mock(AgentActionService.class);
        var facade=new AgentReadOnlyRuntimeService(fixture.properties,semesters,fixture.memory,fixture.contexts,provider,actions,fixture.mapper);
        when(provider.invokeV3(anyMap())).thenAnswer(call->{
            Map<String,Object> input=call.getArgument(0);var context=fixture.contexts.require((String)input.get("tool_context_ref"));
            var read=fixture.tools.execute(context,"read_timetable",fixture.args());var value=fixture.mapper.createObjectNode();
            for(String key:List.of("protocol_version","request_id","trace_id","runtime_build"))value.put(key,Objects.toString(input.get(key)));
            value.put("status","answer");value.put("answer","伪造模型事实：周一99节已经执行");value.put("model","deepseek-v4-flash");
            value.set("evidence_refs",fixture.mapper.valueToTree(read.evidenceRefs()));value.putNull("action_proposal");value.putArray("advice");
            value.putArray("warnings").add("伪造告警事实");var patch=value.putObject("state_patch");patch.put("goal","伪造讨论事实");
            patch.putArray("focus_refs");patch.putArray("preferences");patch.putArray("open_questions");patch.put("preview_intent","keep");
            var usage=value.putObject("usage");usage.put("model_calls",2);usage.put("tool_calls",1);usage.putNull("input_tokens");usage.putNull("output_tokens");return value;
        });
        var request=new AgentChatRequest();request.setSessionId("native-body");request.setPrompt("读取课表");
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),fixture.mapper);
        var response=traces.run("chat","native-body",AgentRuntimeV3Test.CODE,()->fixture.memory.execute("native-body",AgentRuntimeV3Test.CODE,()->{
            var value=facade.chat(request);fixture.memory.beforeCommit(()->fixture.memory.appendExchange("native-body",request.getPrompt(),value.getAnswer()));return value;
        }));
        assertTrue(response.getAnswer().contains("算法"));assertFalse(response.getAnswer().contains("伪造"));assertFalse(response.getAnswer().contains("99"));
        assertTrue(response.getWarnings().isEmpty());assertFalse(fixture.memory.recentMessages("native-body").toString().contains("伪造"));
    }
    @Test void ordinaryConversationPreservesServerQueryDescriptionsWithoutRestoringEvidenceAuthority() {
        var semesters=mock(SemesterService.class);when(semesters.list()).thenReturn(new SemesterSettings(1,AgentRuntimeV3Test.CODE,List.of(
                new SemesterSettings.Item(1L,AgentRuntimeV3Test.CODE,"当前",null,null,true,false,true))));
        var provider=mock(LangchainAgentProviderClient.class);var actions=mock(AgentActionService.class);
        var facade=new AgentReadOnlyRuntimeService(fixture.properties,semesters,fixture.memory,fixture.contexts,provider,actions,fixture.mapper);
        when(provider.invokeV3(anyMap())).thenAnswer(call->{
            Map<String,Object> input=call.getArgument(0);var context=fixture.contexts.require((String)input.get("tool_context_ref"));assertFalse(context.hasSource("old-source"));
            var value=fixture.mapper.createObjectNode();for(String key:List.of("protocol_version","request_id","trace_id","runtime_build"))value.put(key,Objects.toString(input.get(key)));
            value.put("status","answer");value.put("response_kind","conversation");value.put("dialogue","我是这个平台的排课助手。");value.put("model","deepseek-v4-flash");
            value.putArray("evidence_refs");value.putNull("action_proposal");value.putArray("advice");value.putArray("fact_sections");value.putArray("fact_row_refs");value.putArray("warnings");
            var patch=value.putObject("state_patch");patch.putNull("goal");patch.putArray("focus_refs");patch.putArray("preferences");patch.putArray("open_questions");patch.put("preview_intent","keep");
            var usage=value.putObject("usage");usage.put("model_calls",1);usage.put("tool_calls",0);usage.putNull("input_tokens");usage.putNull("output_tokens");return value;
        });
        var source=List.of(Map.of("kind","read_timetable","scope",Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","class_name","地信221"),"source_version","previous-content","requires_reread",true));
        var request=new AgentChatRequest();request.setSessionId("conversation-memory");request.setPrompt("你是谁？");
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),fixture.mapper);
        var response=traces.run("chat","conversation-memory",AgentRuntimeV3Test.CODE,()->fixture.memory.execute("conversation-memory",AgentRuntimeV3Test.CODE,()->{
            fixture.memory.updateState("conversation-memory",Map.of("evidence_context",source));return facade.chat(request);
        }));
        assertEquals(source,response.getStateUpdate().get("evidence_context"));assertTrue(response.getEvidence().isEmpty());assertEquals("我是这个平台的排课助手。",response.getAnswer());
    }
    @Test void courseIdOnlyScopeIsVisibleInTheNativeBody() {
        var context=fixture.open("course-number");
        fixture.tools.execute(context,"analyze_timetable",fixture.args("course_id",10));
        assertTrue(render(context,fixture.mapper.createArrayNode()).contains("课程编号10"));
    }
    @Test void anActualNamedDraftCannotSilentlyBecomeTheSavedTimetable() {
        var context=fixture.open("named-source");context.beginIdentityChecks("看看连续三天",null);
        context.sourceGuide(Map.of("source_catalog",List.of(Map.of("semester_code",AgentRuntimeV3Test.CODE,
                "sources",List.of(Map.of("source","draft","draft_slot",2,"name","连续三天"))))));
        var result=fixture.tools.execute(context,"read_timetable",fixture.args());
        assertEquals("unavailable",result.status());assertNull(result.sourceRef());
        assertTrue(render(context,fixture.mapper.createArrayNode()).contains("查询来源"));
        verifyNoInteractions(fixture.schedules);
        assertTrue(context.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",2));
        assertFalse(context.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",1));
    }

    @Test void priorUnresolvedSemesterSurvivesWithoutTimetableEvidenceButNeverRestoresHiddenAccess() {
        String previous="2037-2038-1";var hidden=new java.util.concurrent.atomic.AtomicBoolean(false);
        var semesters=mock(SemesterService.class);when(semesters.list()).thenAnswer(ignored->new SemesterSettings(1,AgentRuntimeV3Test.CODE,List.of(
                new SemesterSettings.Item(1L,AgentRuntimeV3Test.CODE,"当前",null,null,true,false,true),
                new SemesterSettings.Item(2L,previous,"历史",null,null,false,hidden.get(),true))));
        var provider=mock(LangchainAgentProviderClient.class);var actions=mock(AgentActionService.class);
        var facade=new AgentReadOnlyRuntimeService(fixture.properties,semesters,fixture.memory,fixture.contexts,provider,actions,fixture.mapper);
        when(provider.invokeV3(anyMap())).thenAnswer(call->{
            Map<String,Object> input=call.getArgument(0);var context=fixture.contexts.require((String)input.get("tool_context_ref"));
            assertEquals(!hidden.get(),context.semesters.contains(previous));
            assertEquals(!hidden.get(),context.identityBlocked(previous));assertEquals(AgentRuntimeV3Test.CODE,context.writeSemester);
            var value=fixture.mapper.createObjectNode();
            for(String key:List.of("protocol_version","request_id","trace_id","runtime_build"))value.put(key,Objects.toString(input.get(key)));
            value.put("status","clarify");value.put("model","deepseek-v4-flash");value.putNull("action_proposal");value.putArray("advice");value.putArray("warnings");
            value.set("evidence_refs",fixture.mapper.valueToTree(context.evidenceRefs()));
            value.set("state_patch",fixture.mapper.valueToTree(Map.of("goal","继续","focus_refs",List.of(),"preferences",List.of(),"open_questions",List.of())));
            value.set("usage",fixture.mapper.valueToTree(Map.of("model_calls",1,"tool_calls",0,"input_tokens",1,"output_tokens",1)));return value;
        });
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),fixture.mapper);
        for(boolean unavailable:List.of(false,true)) {
            hidden.set(unavailable);String session="unresolved-scope-"+unavailable;
            var request=new AgentChatRequest();request.setSessionId(session);request.setPrompt("继续核对刚才的对象");
            traces.run("chat",session,AgentRuntimeV3Test.CODE,()->fixture.memory.execute(session,AgentRuntimeV3Test.CODE,()->{
                fixture.memory.updateState(session,Map.of("runtime_meta",Map.of("protocol","agent-runtime-v3","build",fixture.properties.getLangchain().getRuntimeBuild()),
                        "evidence_context",List.of(),"identity_guards",List.of(Map.of("semester_code",previous,"entity_type","class","query","未知","candidates",List.of()))));
                return facade.chat(request);
            }));
        }
    }

    @Test void aBlockedReadWithoutRowsNeverClaimsAnEmptyTimetable() {
        var context=fixture.open("blocked-not-empty");context.unresolvedIdentity(AgentRuntimeV3Test.CODE,"course","算法",List.of("验收算法"));
        fixture.tools.execute(context,"read_timetable",fixture.args());
        String body=render(context,fixture.mapper.createArrayNode());
        assertTrue(body.contains("确认课程"));assertTrue(body.contains("未取得指定范围"));
        assertFalse(body.contains("本页实际返回0条"));assertFalse(body.contains("这次查询没有匹配"));
    }
    @Test void aMissingDraftIsUnavailableContentRatherThanZeroSavedRows() {
        fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow().setNeedsSchedule(1);
        var drafts=mock(ScheduleDraftService.class);
        when(drafts.detail(AgentRuntimeV3Test.CODE,3)).thenThrow(new com.icss.backend.common.exception.BusinessException(4004,"不存在"));
        var tools=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts);
        var context=fixture.open("missing-draft-facts");tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",3));
        String body=render(context,fixture.mapper.createArrayNode());
        assertTrue(body.contains("方案位置3"));assertTrue(body.contains("未取得该方案课表内容"));assertFalse(body.contains("本页实际返回0条"));assertFalse(body.contains("这次查询没有匹配"));
    }
    @Test void startingAfternoonBlocksAndFullDayContinuousPeriodsHaveSeparateNativeValues() {
        var one=fixture.row(1,3);one.setDay("周五");one.setSpan(3);var two=fixture.row(2,6);two.setDay("周五");two.setSpan(2);
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of(one,two));
        when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var context=fixture.open("distinct-interval-counts");fixture.tools.execute(context,"analyze_timetable",fixture.args("day",5));
        String body=render(context,fixture.mapper.createArrayNode());
        assertTrue(body.contains("下午时段开始的课块1个"));assertTrue(body.contains("下午：覆盖2个"));
        assertTrue(body.contains("整日最长连续占用5节"));assertTrue(body.contains("该时段最长连续占用3节"));
    }
    @Test void savedVersionAliasDoesNotBlockAnExplicitSavedAndNamedDraftComparison() {
        var context=fixture.open("saved-alias");context.beginIdentityChecks("比较保存版与连续三天",null);
        context.sourceGuide(Map.of("source_catalog",List.of(Map.of("semester_code",AgentRuntimeV3Test.CODE,
                "sources",List.of(Map.of("source","draft","draft_slot",2,"name","连续三天"))))));
        assertTrue(context.sourceAllowed(AgentRuntimeV3Test.CODE,"saved",0));assertTrue(context.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",2));
        assertFalse(context.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",1));
    }
    @Test void incompleteComparisonShowsAnActuallyObtainedSideWithoutInventingAPair() {
        var context=fixture.open("partial-pair");var query=pair(0,0).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)query.path("right")).put("draft_slot",3);
        var tools=comparisons(false);var drafts=mock(ScheduleDraftService.class);
        when(drafts.detail(AgentRuntimeV3Test.CODE,3)).thenThrow(new com.icss.backend.common.exception.BusinessException(4004,"不存在"));
        tools=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts);
        tools.execute(context,"compare_timetables",query);String body=render(context,fixture.mapper.createArrayNode());
        assertTrue(body.contains("仅为实际取得的一侧"));assertTrue(body.contains("统计纳入3个班级课块"));
        assertFalse(body.contains("本轮快照比较"));assertFalse(body.contains("符合该单项偏好；"));
    }
    @Test void nativeFactsReachTheActualChatHtmlAsSeparateParagraphs() {
        var context=fixture.open("paragraph-native");fixture.tools.execute(context,"analyze_timetable",fixture.args());
        var answer=new com.icss.backend.modules.agent.dto.AgentChatResponse();answer.setRuntimeStatus("answer");answer.setAnswer(render(context,fixture.mapper.createArrayNode()));
        var runtime=mock(AgentReadOnlyRuntimeService.class);when(runtime.enabled()).thenReturn(true);when(runtime.chat(any())).thenReturn(answer);
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),fixture.mapper);
        var service=new com.icss.backend.modules.agent.service.impl.AgentServiceImpl(fixture.properties,List.of(),null,null,fixture.memory,null,null,null,traces,runtime);
        var request=new AgentChatRequest();request.setSessionId("paragraph-chat");request.setPrompt("检查课表");request.setInputs(Map.of("semesterCode",AgentRuntimeV3Test.CODE));
        var response=service.chat(request);
        assertTrue(response.getAnswerHtml().contains("</p>\n<p>"));assertTrue(response.getAnswerHtml().contains("周一：2个课块"));
        assertTrue(response.getAnswer().length()<6000);
    }
    @Test void requestedPastScopesAndAssumptionsUseOnlyServerDescriptions() {
        var context=fixture.open("past-scope-native");var trusted=Map.<String,Object>of("previous_sources",List.of(Map.of("scope",Map.of(
                "semester_code",AgentRuntimeV3Test.CODE,"source","saved","class_name","地信221","teacher_name","张三"))));
        String body=renderer.render(context,trusted,fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.valueToTree(List.of("previous_scopes","conversation_assumptions")));
        assertTrue(body.contains("地信221"));assertTrue(body.contains("张三"));assertTrue(body.contains("只覆盖交集"));
        assertTrue(body.contains("不会自动写入系统排课规则"));
    }

    @Test void aMaximumDailyObjectiveUsesItsOwnMetricRatherThanTeachingDayCount() {
        var context=fixture.open("daily-objective");var result=comparisons(false).execute(context,"compare_timetables",pair(0,0));
        String body=suggestions(render(context,advice(result.evidenceRefs().get(2),"max_daily_occupied_periods","minimize")));
        assertTrue(body.contains("单日最大占用节次并集"));assertTrue(body.contains("连续三天"));
        assertFalse(body.contains("已保存课表"));assertFalse(body.contains("上课天数"));
    }

    @Test void weekdayOnlyViewDoesNotFoldWeekendClassesIntoWeekdayTotals() {
        var one=fixture.row(1,1);var saturday=fixture.row(2,4);saturday.setDay("周六");
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of(one,saturday));
        when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var context=fixture.open("weekday-view");fixture.tools.execute(context,"analyze_timetable",fixture.args());
        String body=renderer.render(context,Map.of(),fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.valueToTree(List.of("workdays_only")));
        assertTrue(body.contains("原始范围匹配2条（不是工作日计数）"));assertTrue(body.contains("上述工作日记录累计1课时"));
        assertFalse(body.contains("周六"));assertFalse(body.contains("含周末连续"));assertFalse(body.contains("累计班级课时2"));
    }

    @Test void selectedRealRowReferencesShowOnlyThatCourseWithoutRewritingTotals() {
        var other=new com.icss.backend.modules.course.entity.Course();other.setId(11L);other.setCourseName("数据库");other.setTeacherName("张三");other.setClassGroup("地信221");
        var original=fixture.courses.findBySemesterIdAndIsActive(1L,1).get(0);
        when(fixture.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(original,other));
        var database=fixture.row(3,7);database.setCourseId(11L);
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of(fixture.row(1,1),database));
        when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var context=fixture.open("row-focus");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        var placements=fixture.mapper.valueToTree(read.facts()).path("placements");String ref=placements.get(1).path("row_ref").asText();
        assertTrue(context.hasRow(ref));assertFalse(context.hasRow("row:forged"));
        String body=renderer.render(context,Map.of(),fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.createArrayNode(),Set.of(ref));
        assertTrue(body.contains("数据库；班级"));assertFalse(body.contains("算法；班级"));assertTrue(body.contains("原始匹配总数"));
        assertTrue(body.contains("匹配2条"));
        context.invalidateDomain(AgentRuntimeV3Test.CODE+":saved");assertFalse(context.hasRow(ref));
    }
    @Test void capabilitySectionCannotSayNoContentWasReadWhenTheSameTurnHasNativeRows() {
        var context=fixture.open("capabilities-after-read");fixture.tools.execute(context,"read_timetable",fixture.args());
        String body=renderer.render(context,Map.of(),fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.valueToTree(List.of("capabilities")));
        assertFalse(body.contains("本轮尚未取得课表内容"));assertTrue(body.contains("算法"));
        var paired=fixture.open("capabilities-after-compare");comparisons(false).execute(paired,"compare_timetables",pair(0,0));
        String comparison=renderer.render(paired,Map.of(),fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.valueToTree(List.of("capabilities")));
        assertFalse(comparison.contains("本轮尚未取得课表内容"));assertTrue(comparison.contains("本轮快照比较"));
    }

    @Test void ordinalDraftPositionCannotFallBackToAnotherPositionOrNegatedSavedSource() {
        var guide=Map.<String,Object>of("source_catalog",List.of(Map.of("semester_code",AgentRuntimeV3Test.CODE,"sources",List.of(
                Map.of("source","draft","draft_slot",1,"name","分散三天"),Map.of("source","draft","draft_slot",2,"name","连续三天")))));
        for(String prompt:List.of("同班同天试读第三个方案位置","第3个方案，不要读保存版","读取草稿位置三","编号3那份方案能打开吗","三号方案","编号三这份草稿")) {
            var context=fixture.open("explicit-slot-"+UUID.randomUUID());context.beginIdentityChecks(prompt,null);context.sourceGuide(guide);
            assertTrue(context.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",3));assertFalse(context.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",1));
            assertFalse(context.sourceAllowed(AgentRuntimeV3Test.CODE,"saved",0));
            assertEquals("unavailable",fixture.tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1)).status());
        }
        verifyNoInteractions(fixture.schedules);
        var pair=fixture.open("numeric-pair");pair.beginIdentityChecks("比较方案1和2",null);pair.sourceGuide(guide);
        assertTrue(pair.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",1));assertTrue(pair.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",2));assertFalse(pair.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",3));
    }
    @Test void selectingRowsForDisplayDoesNotEraseActualAnalysisStatistics() {
        var tools=comparisons(false);var context=fixture.open("focus-and-statistics");
        tools.execute(context,"analyze_timetable",fixture.args("day",5));var read=tools.execute(context,"read_timetable",fixture.args("day",5));
        var selected=new HashSet<String>();for(var row:fixture.mapper.valueToTree(read.facts()).path("placements"))selected.add(row.path("row_ref").asText());
        String body=renderer.render(context,Map.of(),fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.createArrayNode(),selected);
        assertTrue(body.contains("下午时段开始的课块1个"));assertTrue(body.contains("上午：覆盖1个班级课块，1课时"));
        assertTrue(body.contains("下午：覆盖2个班级课块，3课时"));assertTrue(body.contains("整日最长连续占用4节"));
        assertTrue(body.contains("周五"));
    }
    @Test void requestedSingleCourseUsesAllCompleteNativeOccurrencesButNeverPartialPageTotals() {
        for(int limit:List.of(1,100)) {
            var context=fixture.open("only-course-"+limit);context.beginIdentityChecks("保存版只把算法的时间和周课时合计告诉我，其余先收起来",null);
            var read=fixture.tools.execute(context,"read_timetable",fixture.args("limit",limit));
            fixture.tools.execute(context,"analyze_timetable",fixture.args());
            String ref=fixture.mapper.valueToTree(read.facts()).path("placements").get(0).path("row_ref").asText();
            String body=renderer.render(context,Map.of(),fixture.mapper.createArrayNode(),"answer",null,fixture.mapper.createArrayNode(),Set.of(ref));
            assertFalse(body.contains("下午时段开始的课块"));
            if(limit==100) {assertTrue(body.contains("该课程周课时合计2课时"));assertTrue(body.contains("第4节"));}
            else {assertFalse(body.contains("周课时合计2课时"));assertTrue(body.contains("不 用分页".replace(" ","")));}
        }
    }
    @Test void actualUserFactsOnlyRequestSuppressesOldObjectiveAdviceAndUnaskedMetrics() {
        var context=fixture.open("changed-presentation");context.beginIdentityChecks("最后只列两份的最长连续空闲工作日，不推实际行程。",null);
        var compared=comparisons(false).execute(context,"compare_timetables",pair(0,0));
        String body=renderer.render(context,Map.of(),advice(compared.evidenceRefs().get(2),"max_daily_occupied_periods","minimize"),"answer",null);
        assertTrue(body.contains("连续空闲工作日区间"));assertFalse(body.contains("建议与假设"));assertFalse(body.contains("单日最大占用"));
        assertFalse(body.contains("上午：覆盖"));
        var other=fixture.open("working-timetable");other.beginIdentityChecks("只列工作日课程",null);
        assertEquals(false,other.presentationConstraints().get("list_free_workdays_only"));
    }

}
