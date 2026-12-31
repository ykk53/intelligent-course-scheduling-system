package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.provider.impl.LangchainAgentProviderClient;
import com.icss.backend.modules.report.service.SemesterService;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Bounded v3 orchestration; only Java creates pending previews from verified model selections. */
@Service
public class AgentReadOnlyRuntimeService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.beans.factory.ObjectProvider<com.icss.backend.modules.schedule.optimization.ScheduleOptimizationService> optimizations;
    private static final String PROTOCOL = "agent-runtime-v3";
    private static final Set<String> RESULT_KEYS = Set.of("protocol_version", "request_id", "trace_id", "status", "response_kind", "query_control", "dialogue", "reply", "answer", "advice", "fact_sections", "fact_row_refs", "evidence_refs", "state_patch", "action_proposal", "warnings", "runtime_build", "model", "usage");
    private static final Set<String> PATCH_KEYS = Set.of("goal", "focus_refs", "preferences", "open_questions", "preview_intent");
    private final AgentProperties properties;
    private final SemesterService semesters;
    private final AgentConversationMemoryService memory;
    private final AgentRuntimeContexts contexts;
    private final LangchainAgentProviderClient provider;
    private final AgentActionService actions;
    private final ObjectMapper mapper;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AgentChangeCandidateService candidates;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AgentReadTools nativeReaders;

    public AgentReadOnlyRuntimeService(AgentProperties properties, SemesterService semesters, AgentConversationMemoryService memory,
            AgentRuntimeContexts contexts, LangchainAgentProviderClient provider, AgentActionService actions, ObjectMapper mapper) {
        this.properties=properties;this.semesters=semesters;this.memory=memory;this.contexts=contexts;this.provider=provider;this.actions=actions;this.mapper=mapper;
    }

    public boolean enabled() {
        String protocol = properties.getLangchain().getRuntimeProtocol();
        if (!Set.of("v2", "v3").contains(protocol)) throw new BusinessException(4105,"未知助手运行协议");
        if ("v3".equals(protocol) && !"langchain".equals(properties.getProvider())) throw new BusinessException(4105,"v3仅支持显式LangChain主链路");
        return "v3".equals(protocol);
    }

    public static String pageSemester(AgentChatRequest request) {
        if (request.getInputs() != null) for (String key : List.of("semesterCode", "semester_code")) {
            Object value=request.getInputs().get(key);
            if (value instanceof String text && !text.isBlank()) return text.trim();
        }
        return "";
    }

    public AgentChatResponse chat(AgentChatRequest request) {
        var settings = semesters.list();
        Set<String> readable = settings.semesters().stream().filter(item -> !item.hidden()).map(item -> item.code()).collect(Collectors.toSet());
        String page = memory.semester();
        if (!page.isEmpty() && !readable.contains(page)) throw new BusinessException(4030,"所选学期不在可读范围");
        var state = memory.state(request.getSessionId());
        var queryTask=AgentQueryMemory.restore(state.get("query_task"));
        var recentMessages=memory.recentMessages(request.getSessionId());
        var taskContinuation=AgentTaskContinuation.prepare(state,recentMessages,request.getPrompt(),memory.scopeChanged());
        queryTask=AgentQueryMemory.restore(taskContinuation.get("query_task"));
        String pendingRequest=AgentQueryMemory.pendingRequest(state.get("pending_request"),recentMessages,state.get("identity_guards"));
        var taskMemory=AgentConversationContext.forTurn(state,queryTask,pendingRequest);
        boolean semesterReply=request.getPrompt().trim().matches("20\\d{2}-20\\d{2}-[12]") && AgentQueryMemory.hasEntity(queryTask);
        Object meta = state.get("runtime_meta");
        if (meta instanceof Map<?,?> old && (!PROTOCOL.equals(old.get("protocol")) || !properties.getLangchain().getRuntimeBuild().equals(old.get("build"))))
            throw new BusinessException(4002,"会话运行版本已变化，请新建会话后重试");
        if (meta == null || memory.scopeChanged()) memory.guarded(() -> {if(memory.scopeChanged())actions.invalidateIncludingOptimizations(request.getSessionId());else actions.invalidate(request.getSessionId());return null;});
        Set<String> explicit = new LinkedHashSet<>();
        var matcher = Pattern.compile("20\\d{2}-20\\d{2}-[12]").matcher(request.getPrompt());
        while (matcher.find()) explicit.add(matcher.group());
        if (!readable.containsAll(explicit)) throw new BusinessException(4030,"请求的学期不在可读范围");
        String defaultSemester = explicit.size() == 1 ? explicit.iterator().next() : !page.isEmpty() ? page : settings.currentSemesterCode();
        Set<String> requestScope = new LinkedHashSet<>(!explicit.isEmpty() ? explicit : defaultSemester == null ? Set.of() : Set.of(defaultSemester));
        // Restore only previously server-verified query scopes that remain readable now.
        // A new explicit semester replaces old query choices; write scope remains the page.
        if(explicit.isEmpty() && meta instanceof Map<?,?> && state.get("evidence_context") instanceof List<?> previous) {
            for(Object item:previous)if(item instanceof Map<?,?> description && description.get("scope") instanceof Map<?,?> oldScope
                    && oldScope.get("semester_code") instanceof String code && readable.contains(code))requestScope.add(code);
        }
        if(explicit.isEmpty() && meta instanceof Map<?,?> && state.get("identity_guards") instanceof List<?> guards) {
            for(Object item:guards)if(item instanceof Map<?,?> guard && guard.get("semester_code") instanceof String code && readable.contains(code))requestScope.add(code);
        }
        if(!page.isEmpty())requestScope.add(page);
        String activeSemester=AgentConversationContext.activeSemester(taskMemory);
        if(explicit.isEmpty() && readable.contains(activeSemester))requestScope.add(activeSemester);
        var context = contexts.open(memory.runtimeSnapshot(), requestScope, AgentTraceService.id(), request.getRequestId()==null?UUID.randomUUID().toString():request.getRequestId(),page);
        memory.afterCompletion(()->contexts.close(context));
        JsonNode inputs=mapper.valueToTree(request.getInputs());
        AgentChatChoices.accept(inputs.get("choice"),state,taskContinuation,context,memory.scopeChanged());
        if (inputs.hasNonNull("page_focus") && !inputs.hasNonNull("choice") && nativeReaders!=null
                && (explicit.isEmpty() || explicit.equals(Set.of(page))) && !Boolean.TRUE.equals(taskContinuation.get("continuing"))) {
            context.pageFocus=nativeReaders.pageFocus(page,inputs.get("page_focus"),request.getPrompt());
        }
        boolean optimizationEnabled=optimizations!=null && optimizations.getObject().enabled() && com.icss.backend.common.security.AuthContext.get().getRoles().contains("ADMIN");
        if(optimizationEnabled && request.getInputs()!=null && request.getInputs().get("workbench_snapshot")!=null) {
            try{context.optimizationWorkbench=mapper.convertValue(request.getInputs().get("workbench_snapshot"),com.icss.backend.modules.schedule.dto.ScheduleSaveRequest.class);}catch(Exception e){throw new BusinessException(4001,"工作台快照格式无效");}
        }
        Object previousGuards=state.get("identity_guards");
        if(semesterReply && previousGuards instanceof List<?> guards)previousGuards=guards.stream().filter(item->item instanceof Map<?,?> guard && request.getPrompt().trim().equals(guard.get("semester_code"))).toList();
        context.beginIdentityChecks(request.getPrompt(),previousGuards);
        if(semesterReply) {
            queryTask.put("semester_code",request.getPrompt().trim());context.resumeQuery(queryTask);
        }
        if(nativeReaders!=null)nativeReaders.confirmUserIdentity(context,request.getPrompt(),memory.scopeChanged()?Map.of():state.get("response_context"),recentMessages,queryTask);
        boolean identityReply=!context.confirmedIdentities().isEmpty();
        if(identityReply){queryTask=AgentQueryMemory.corrected(queryTask,context);context.resumeQuery(queryTask);}
        boolean continuingTask=Boolean.TRUE.equals(taskContinuation.get("continuing")) && context.identityGuards().isEmpty() && !semesterReply;
        if(continuingTask) {
            context.resumeQuery(queryTask);
            if(taskContinuation.get("selected_slot") instanceof Map<?,?> selected)context.selectSlot(mapper.convertValue(selected,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
        }
        {
            Map<String,Object> system = new LinkedHashMap<>();
            system.put("server_time", OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).toString());
            system.put("timezone", "Asia/Shanghai");system.put("current_scheduling_semester",settings.currentSemesterCode());
            system.put("semester_settings_version",settings.version());system.put("teaching_calendar_available",false);
            Map<String,Object> scope = new LinkedHashMap<>();scope.put("page_semester",page);scope.put("explicit_semesters",explicit);
            scope.put("default_read_semester",defaultSemester);scope.put("allowed_read_semesters",requestScope.stream().sorted().toList());
            boolean previewEnabled=candidates!=null && !page.isEmpty() && candidates.canPreview(page);
            var optimizationView=optimizationEnabled?optimizations.getObject().current(request.getSessionId()):null;
            scope.put("default_source","saved");scope.put("write_enabled",false);scope.put("preview_semester",page);
            String initialEvidence = context.register(Map.of("kind","runtime_context","semester_settings_version",settings.version(),"scope",scope,"system_context",system));
            Map<String,Object> trusted = new LinkedHashMap<>(Map.of("system_context",system,"scope",scope,
                    "response_policy","grounded_narrative_v1",
                    "capabilities",Map.of("tools",AgentRuntimeContexts.TOOLS.stream().filter(tool->optimizationEnabled || !AgentOptimizationTools.TOOLS.contains(tool)).filter(tool->optimizationView!=null || !AgentOptimizationTools.TOOLS.contains(tool) || Set.of("read_optimization_scope","prepare_schedule_optimization").contains(tool)).filter(tool->previewEnabled || !tool.equals("check_change_candidates")).sorted().toList(),"can_read_unsaved_workbench",context.optimizationWorkbench!=null,"can_prepare_optimization",optimizationEnabled,"optimization_tool_effects","preparation_metadata_only; confirmation_button_required","can_create_preview",previewEnabled,"can_retrieve_policy",false),
                    "pending_preview",Optional.ofNullable(actions.currentPreview(request.getSessionId(),page)).filter(action->action.get("actionId") instanceof String).map(action->Map.of("summary",Objects.toString(action.get("summary"),""),"expires_at",Objects.toString(action.get("expiresAt"),""))).orElse(Map.of()),
                    "previous_sources",state.getOrDefault("evidence_context",List.of()),
                    "evidence_refs",List.of(initialEvidence)));
            if(optimizationEnabled) {
                if(optimizationView!=null)trusted.put("optimization_task",AgentOptimizationTools.summary(optimizationView));
            }
            if (!context.pageFocus.isEmpty()) trusted.put("page_focus",context.pageFocus);
            if (!context.pickedPoolIds.isEmpty()) trusted.put("picked_pool_tasks",Map.of("class_name",context.pickedPoolClass,"ids",context.pickedPoolIds));
            trusted.put("identity_guards",context.identityGuards());
            trusted.put("query_task",queryTask);trusted.put("resuming_query",semesterReply || identityReply || continuingTask);
            trusted.put("task_selection",semesterReply?Map.of():taskContinuation.getOrDefault("task_selection",Map.of()));trusted.put("selected_slot",context.selectedSlot());
            trusted.put("slot_selection_unavailable",Boolean.TRUE.equals(taskContinuation.get("slot_selection_unavailable")));
            trusted.put("confirmed_identities",context.confirmedIdentities());trusted.put("pending_request",pendingRequest);
            trusted.put("task_memory",AgentConversationContext.previewStatus(taskMemory,trusted.get("pending_preview") instanceof Map<?,?> preview && !preview.isEmpty()));
            var nativeSelection=AgentConversationContext.selection(trusted.get("task_memory"),queryTask);
            if(trusted.get("task_selection") instanceof Map<?,?> selectedTask && !selectedTask.isEmpty())nativeSelection=mapper.convertValue(selectedTask,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
            if (context.pageFocus.containsKey("course_id")) {
                var focusedQuery=Map.<String,Object>of("semester_code",page,"source","saved","class_name",context.pageFocus.get("class_name"),"course_name",context.pageFocus.get("course_name"));
                nativeSelection=Map.of("scope",AgentTaskContinuation.scope(focusedQuery),"task_type",context.pageFocus.get("task_type"));
                trusted.put("query_task",focusedQuery);
                trusted.put("task_selection",nativeSelection);
            }
            context.rememberTaskSelection(nativeSelection);
            trusted.put("reply_facts",AgentReplyFacts.initial(context,trusted,mapper));
            if(!memory.scopeChanged() && state.get("response_context") instanceof Map<?,?> previousReply) {
                var continuation=new LinkedHashMap<String,Object>();
                for(String key:List.of("next_step","last_reply"))if(previousReply.get(key) instanceof String value && value.length()<=1800)continuation.put(key,value);
                if(optimizationEnabled && "choose_optimization_tasks".equals(continuation.get("next_step"))
                        && previousReply.get("optimization_selection") instanceof Map<?,?> choice
                        && page.equals(choice.get("semester_code")) && choice.get("class_name") instanceof String name
                        && choice.get("limit") instanceof Number limit) {
                    context.optimizationSelection=Map.of("semester_code",page,"class_name",name,"limit",limit.intValue());
                    continuation.put("optimization_selection",context.optimizationSelection);
                }
                if(previousReply.get("option_count") instanceof Number count && count.intValue()>0 && count.intValue()<=5)continuation.put("option_count",count.intValue());
                var priorChoices=AgentTaskContinuation.retainedOptions(previousReply.get("slot_choices"),trusted.get("task_selection"));if(!priorChoices.isEmpty()) {
                    continuation.put("slot_choices",priorChoices);
                    if(previousReply.get("choice_batch") instanceof String batch) continuation.put("choice_batch",batch);
                }
                trusted.put("response_context",continuation);
                trusted.put("selection_required","choose_slot".equals(continuation.get("next_step")) && continuation.get("option_count") instanceof Integer count && count>1 && AgentQueryMemory.acknowledgementWithoutChoice(request.getPrompt()));
            }
            trusted.put("awaiting_semester",Boolean.TRUE.equals(state.get("awaiting_semester")));
            trusted.put("presentation_constraints",context.presentationConstraints());
            if(nativeReaders!=null) {
                var guide=nativeReaders.contextGuide(requestScope,request.getPrompt());context.sourceGuide(guide);trusted.put("native_guide",guide);
            }
            Map<String,Object> body=new LinkedHashMap<>();
            body.put("protocol_version",PROTOCOL);body.put("request_id",context.requestId);body.put("trace_id",context.traceId);
            body.put("session_ref",request.getSessionId());body.put("input",request.getPrompt());body.put("runtime_context",trusted);
            // Old discussion is user context, never transport authority or old active evidence.
            body.put("conversation_state",discussion(state));body.put("recent_messages",recentMessages);
            body.put("deadline_at",context.deadline.toString());body.put("budget",Map.of("model_calls",6,"tool_calls",8));
            body.put("tool_context_ref",context.ref);body.put("runtime_build",properties.getLangchain().getRuntimeBuild());
            JsonNode result = AgentTraceService.span("python_runtime_v3",()->provider.invokeV3(body));
            contexts.require(context.ref);
            return validateAndProject(request,context,result,trusted);
        }
    }

    private Map<String,Object> discussion(Map<String,Object> state) {
        Map<String,Object> result=new LinkedHashMap<>();result.put("goal",null);result.put("focus_refs",List.of());
        result.put("preferences",List.of());result.put("open_questions",List.of());
        if (state.get("discussion") instanceof Map<?,?> old) {
            for (String key:List.of("goal","preferences","open_questions")) if(old.containsKey(key)) result.put(key,old.get(key));
        }
        return result;
    }

    private AgentChatResponse validateAndProject(AgentChatRequest request, AgentRuntimeContexts.Context context, JsonNode result,Map<String,Object> trusted) {
        rejectUnknown(result,RESULT_KEYS);
        equal(result,"protocol_version",PROTOCOL);equal(result,"request_id",context.requestId);equal(result,"trace_id",context.traceId);
        equal(result,"runtime_build",properties.getLangchain().getRuntimeBuild());
        String status=text(result,"status",30);
        if (!Set.of("answer","clarify","partial","failed","proposal").contains(status)) throw invalid();
        AgentRuntimeContexts.Context.ChangeCandidate proposal=null;
        if(!result.path("action_proposal").isNull()) {
            if(!status.equals("proposal") || candidates==null)throw invalid();
            rejectUnknown(result.path("action_proposal"),Set.of("candidate_ref"));
            proposal=context.requireCandidate(text(result.path("action_proposal"),"candidate_ref",100));
        } else if(status.equals("proposal"))throw invalid();
        List<String> refs=strings(result.path("evidence_refs"),24,100);
        if (!refs.stream().allMatch(context::hasEvidence)) throw invalid();
        if(proposal!=null && !refs.contains(proposal.evidenceRef()))throw invalid();
        JsonNode patch=result.path("state_patch");rejectUnknown(patch,PATCH_KEYS);
        String previewIntent=patch.path("preview_intent").asText("keep");
        if(!Set.of("keep","replace","cancel").contains(previewIntent) || proposal!=null && previewIntent.equals("cancel"))throw invalid();
        if (!patch.path("goal").isNull()) text(patch,"goal",1000);
        List<String> focus=strings(patch.path("focus_refs"),8,100);
        if (!focus.stream().allMatch(context::hasSource)) throw invalid();
        strings(patch.path("preferences"),10,500);strings(patch.path("open_questions"),10,500);
        strings(result.path("warnings"),10,500); // Private model/runtime diagnostics, not user facts.
        JsonNode advice=result.path("advice").deepCopy();
        var selectedRows=new ArrayList<>(result.path("fact_row_refs").isMissingNode()?List.<String>of():strings(result.path("fact_row_refs"),12,100));
        for(String ref:AgentBusinessNarrative.validate(context,result)){String row=context.requireReplyFact(ref).rowRef();if(row!=null && !selectedRows.contains(row))selectedRows.add(row);}
        if(!selectedRows.stream().allMatch(context::hasRow))throw invalid();
        var factSections=result.path("fact_sections");
        if(!factSections.isMissingNode() && strings(factSections,4,50).stream().anyMatch(section->!Set.of("previous_scopes","conversation_assumptions","count_definitions","capabilities","workdays_only","context","change_target").contains(section)))throw invalid();
        AgentResponseComposer.validate(context,result,status,previewIntent);
        String queryControl=result.path("query_control").asText("keep");
        if(!Set.of("keep","await_semester","cancel_query").contains(queryControl))throw invalid();
        if(!queryControl.equals("keep") && (context.hasToolAttempts() || !previewIntent.equals("keep") || proposal!=null))throw invalid();
        if(queryControl.equals("cancel_query") && !AgentQueryMemory.explicitCancellation(request.getPrompt()))throw invalid();
        Map<String,Object> discussion=mapper.convertValue(patch,new com.fasterxml.jackson.core.type.TypeReference<>(){});
        // Request-local references are never restored as cross-turn authorization.
        discussion.put("focus_refs",List.of());
        JsonNode usage=result.path("usage");rejectUnknown(usage,Set.of("model_calls","tool_calls","input_tokens","output_tokens"));
        for(String field:List.of("model_calls","tool_calls")) {
            var number=usage.path(field);int max=field.equals("model_calls")?6:8;
            if(!number.isIntegralNumber() || !number.canConvertToInt() || number.intValue()<0 || number.intValue()>max)throw invalid();
        }
        for(String field:List.of("input_tokens","output_tokens")) {
            var number=usage.path(field);
            if(!number.isNull() && (!number.isIntegralNumber() || !number.canConvertToInt() || number.intValue()<0 || number.intValue()>1000000))throw invalid();
        }
        var response=new AgentChatResponse();response.setProvider("langchain");response.setModel(text(result,"model",100));
        response.setSessionId(request.getSessionId());response.setCreatedAt(Instant.now().toEpochMilli());
        response.setAnswer("正在准备本轮系统记录。");
        response.setRuntimeStatus(status);response.setEvidence(context.evidence(context.evidenceRefs()));response.setWarnings(List.of());
        response.setNextAction(status.equals("clarify")?"clarify":"show_result");
        response.setRouting(Map.of("engine",PROTOCOL,"phase",status));
        var privateWarnings=new HashSet<String>();for(var warning:result.path("warnings"))privateWarnings.add(warning.asText());
        response.setRuntimeTrace(Map.of("usage",mapper.convertValue(usage,Map.class),"evidence_count",refs.size(),"runtime_build",properties.getLangchain().getRuntimeBuild(),
                "narration_filtered",privateWarnings.contains("native_clause_filter_applied"),"native_reply_fallback",privateWarnings.contains("native_reply_fallback")));
        var recoverable=response.getEvidence().stream().filter(item->item.get("scope") instanceof Map && item.get("source_ref") instanceof String && !"list_timetable_sources".equals(item.get("kind")))
                .limit(8).map(item->Map.of("kind",item.get("kind"),"scope",item.get("scope"),"source_version",item.get("source_version"),"requires_reread",true)).distinct().toList();
        response.setStateUpdate(Map.of("schema_version",3,"discussion",discussion,"evidence_context",recoverable,
                "runtime_meta",Map.of("protocol",PROTOCOL,"build",properties.getLangchain().getRuntimeBuild())));
        if(AgentResponseComposer.conversational(result)) {
            // Ordinary conversation retains server-verified query descriptions,
            // never old active evidence/row/candidate authority.
            var preserved=new LinkedHashMap<>(response.getStateUpdate());
            preserved.put("evidence_context",trusted.getOrDefault("previous_sources",List.of()));response.setStateUpdate(preserved);
        }
        final var selected=proposal;
        memory.beforeCommit(()->{
            actions.lockSemester(context.writeSemester);
            if(selected!=null) {
                var checked=candidates.revalidate(context,selected);
                actions.registerStructured(request,response,checked);
            } else {
                if(!status.equals("failed") && !previewIntent.equals("keep") && context.optimizationTask.isEmpty())actions.invalidate(request.getSessionId());
                var restored=actions.currentPreview(request.getSessionId(),context.writeSemester);
                response.setPendingAction(restored!=null && restored.get("actionId") instanceof String?restored:null);
            }
            // Only after final native revalidation/registration/restoration do pending
            // facts become user text. The later callback saves this exact Java body.
            if(queryControl.equals("cancel_query")){if(optimizations!=null && optimizations.getObject().enabled())optimizations.getObject().invalidateSession(request.getSessionId());context.cancelQuery();}
            response.setAnswer(queryControl.equals("await_semester")?"你指的是哪个学年，例如 2025-2026-2？":new AgentResponseComposer(mapper).compose(context,trusted,result,status,response.getPendingAction(),Set.copyOf(selectedRows)));
            if(queryControl.equals("keep")) {
                String summary=new AgentResponseComposer(mapper).summary(context,result,status,response.getPendingAction());
                if(summary!=null){response.setAnswerDetails(response.getAnswer());response.setAnswer(summary);}
                if(!AgentResponseComposer.conversational(result) && "grounded_narrative_v1".equals(trusted.get("response_policy")))
                    response.setAnswerDetails(new AgentNativeFactRenderer(mapper).render(context,trusted,result.path("advice"),status,response.getPendingAction(),result.path("fact_sections"),Set.copyOf(selectedRows)));
            }
            response.setEvidence(AgentResponseComposer.publicEvidence(context,result));
            var savedState=new LinkedHashMap<>(response.getStateUpdate());
            savedState.put("query_task",queryControl.equals("cancel_query")?Map.of():AgentQueryMemory.capture(context,trusted.get("query_task")));
            var capturedTask=AgentQueryMemory.restore(savedState.get("query_task"));
            Object rememberedSelection=trusted.get("task_selection");
            if(!(rememberedSelection instanceof Map<?,?> rememberedMap) || rememberedMap.isEmpty())rememberedSelection=AgentConversationContext.selection(trusted.get("task_memory"),capturedTask);
            savedState.put("task_selection",queryControl.equals("cancel_query") || response.getPendingAction()!=null?Map.of():AgentTaskContinuation.captureTask(context,capturedTask,rememberedSelection,request.getPrompt(),Objects.toString(trusted.get("pending_request"),"")));
            String pendingRequest=AgentQueryMemory.capturePendingRequest(context,Objects.toString(trusted.get("pending_request"),""),request.getPrompt(),
                    Boolean.TRUE.equals(trusted.get("resuming_query")),queryControl.equals("cancel_query"),response.getPendingAction()!=null);
            var continuation=new LinkedHashMap<String,Object>(AgentBusinessNarrative.continuation(result));
            if((AgentResponseComposer.conversational(result) || Boolean.TRUE.equals(trusted.get("selection_required"))) && trusted.get("response_context") instanceof Map<?,?> prior)
                for(String key:List.of("next_step","option_count"))if(prior.get(key) instanceof String || prior.get(key) instanceof Integer)continuation.put(key,prior.get(key));
            String next=Objects.toString(continuation.get("next_step"),"none");
            if(next.equals("choose_optimization_tasks")) {
                var choice=context.observations().stream().filter(observation->observation.tool().equals("read_optimization_scope"))
                        .map(observation->observation.result().path("facts"))
                        .filter(facts->Set.of("choose_tasks","over_limit").contains(facts.path("insertion_next").asText()))
                        .reduce((first,last)->last);
                choice.ifPresent(facts->{
                    int limit=facts.path("insertion_limit").asInt();
                    continuation.put("optimization_selection",Map.of("semester_code",context.writeSemester,
                            "class_name",facts.path("class_name").asText(),"limit",limit));
                    if (facts.path("pool_choices").isArray() && !facts.path("pool_choices").isEmpty()) {
                        var pool=facts.path("pool_choices");
                        var ids=new ArrayList<Long>(); pool.forEach(task -> ids.add(task.path("id").longValue()));
                        continuation.put("choice_batch",context.requestId); continuation.put("pool_ids",ids);
                        response.setChoice(Map.of("kind","pool","batch",context.requestId,"limit",limit,"tasks",pool));
                        String prefix=facts.path("message").asText().contains("超过本次补入上限")?"指定的课程超过本次补入上限。":"";
                        response.setAnswer(prefix+"该班有"+ids.size()+"项待排教学任务，本次最多选"+limit+"项。可以勾选，也可以直接告诉我课程名称。");
                    }
                });
            }
            var offered=AgentIdentityConfirmation.offered(context,response.getAnswer(),next);
            if(!offered.isEmpty())continuation.put("identity_confirmation",offered);
            if(next.equals("choose_slot"))for(var observation:context.observations())if(observation.tool().equals("find_available_slots") && observation.result().path("facts").path("options").isArray())continuation.put("option_count",observation.result().path("facts").path("options").size());
            var choices=AgentTaskContinuation.captureOptions(context,result,capturedTask);
            String restricted=!choices.isEmpty() && candidates!=null && "saved".equals(capturedTask.get("source"))?
                    Objects.toString(candidates.savedPreviewRestriction(context.writeSemester),""):"";
            if (!restricted.isBlank()) {
                continuation.put("next_step","none"); continuation.remove("option_count");
                response.setAnswer(restricted+"。你可以在对话中说明要保留的要求并请求优化方案。");
            } else if(!choices.isEmpty()) {
                continuation.put("slot_choices",choices);
                continuation.put("choice_batch",context.requestId);
                var card=new LinkedHashMap<>(AgentChatChoices.slots(context.requestId,choices));
                String common="both".equals(choices.get(0).get("task_type"))?"，均无需移动其他课程":"";
                // Keep the complete textual answer for text-only clients and conversational history.
                // The UI renders the same verified choices as individual rows.
                card.put("summary","《"+capturedTask.get("course_name")+"》有"+choices.size()+"个已核验的备选"+common+"。请选择一个查看预览。");
                response.setChoice(card);
            }
            else if((AgentResponseComposer.conversational(result) || Boolean.TRUE.equals(trusted.get("selection_required"))) && next.equals("choose_slot")
                    && trusted.get("response_context") instanceof Map<?,?> previous) {
                var prior=AgentTaskContinuation.retainedOptions(previous.get("slot_choices"),savedState.get("task_selection"));if(!prior.isEmpty()) {
                    continuation.put("slot_choices",prior);
                    if(previous.get("choice_batch") instanceof String batch) continuation.put("choice_batch",batch);
                }
            }
            if(!queryControl.equals("cancel_query") && response.getPendingAction()==null && !next.equals("none") && context.identityGuards().isEmpty())
                pendingRequest=Objects.toString(trusted.get("pending_request"),"").isBlank()?request.getPrompt():Objects.toString(trusted.get("pending_request"));
            if(!AgentResponseComposer.conversational(result) && !next.equals("none") && AgentConversationContext.replacesTask(trusted.get("task_memory"),capturedTask,Boolean.TRUE.equals(trusted.get("resuming_query"))))pendingRequest=request.getPrompt();
            continuation.put("last_reply",response.getAnswer().substring(0,Math.min(1800,response.getAnswer().length())));
            savedState.put("response_context",queryControl.equals("cancel_query")?Map.of():continuation);savedState.put("pending_request",pendingRequest);
            savedState.put("awaiting_semester",queryControl.equals("await_semester"));
            if(queryControl.equals("cancel_query")){savedState.put("evidence_context",List.of());savedState.put("discussion",Map.of("focus_refs",List.of(),"preferences",List.of(),"open_questions",List.of()));}
            Map<String,Object> active=response.getPendingAction();
            savedState.put("identity_guards",context.identityGuards());
            savedState.put("action_context",active==null?Map.of("status","none"):Map.of("status","awaiting_confirmation",
                    "action_id",active.get("actionId"),"semester_code",active.get("semesterCode"),"expires_at",active.get("expiresAt")));
            if(!context.optimizationTask.isEmpty())savedState.put("optimization_task",context.optimizationTask);
            savedState.put("conversation_memory",AgentConversationContext.capture(context,trusted.get("task_memory"),savedState,result,request.getPrompt(),response.getAnswer(),active));
            response.setStateUpdate(savedState);
        });
        return response;
    }

    private void rejectUnknown(JsonNode value,Set<String> allowed) {
        if (!value.isObject()) throw invalid();
        value.fieldNames().forEachRemaining(key->{if(!allowed.contains(key))throw invalid();});
    }
    private void equal(JsonNode value,String key,String expected) {if(!expected.equals(text(value,key,100)))throw invalid();}
    private String text(JsonNode value,String key,int max) {
        JsonNode node=value.path(key);
        if(!node.isTextual() || node.asText().isBlank() || node.asText().length()>max)throw invalid();return node.asText();
    }
    private List<String> strings(JsonNode value,int count,int length) {
        if(!value.isArray() || value.size()>count)throw invalid();List<String> result=new ArrayList<>();
        for(var item:value) {if(!item.isTextual() || item.asText().length()>length)throw invalid();result.add(item.asText());}return List.copyOf(result);
    }
    private BusinessException invalid() {return new BusinessException(4402,"助手响应未通过协议与证据校验，本次未执行操作");}
}
