package com.icss.backend.modules.agent.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.repository.AgentConversationRepository;
import com.icss.backend.modules.agent.repository.AgentConversationRepository.Snapshot;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.Mode;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/** Bounded single-instance, request-only authority. Removed when its owning call ends. */
@Service
public class AgentRuntimeContexts implements InternalServiceAuthenticator {
    public static final Set<String> TOOLS = Set.of("resolve_entities", "read_timetable", "analyze_timetable", "compare_timetables", "list_timetable_sources", "read_rules_and_exclusions", "check_change_candidates", "find_available_slots", "read_task_progress", "read_change_history", "read_optimization_scope", "prepare_schedule_optimization", "read_schedule_optimization", "revise_schedule_optimization", "select_schedule_optimization", "cancel_schedule_optimization", "prepare_schedule_optimization_undo");
    private final AgentProperties properties;
    private final AgentConversationRepository conversations;
    private final AgentRunRegistry runs;
    private final Map<String,Context> active = new HashMap<>();
    private final Semaphore toolCapacity = new Semaphore(24);

    public AgentRuntimeContexts(AgentProperties properties, AgentConversationRepository conversations) {
        this(properties,conversations,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public AgentRuntimeContexts(AgentProperties properties,AgentConversationRepository conversations,AgentRunRegistry runs) {
        this.properties=properties;this.conversations=conversations;this.runs=runs;
    }

    public Context open(Snapshot row, Set<String> semesters, String traceId) {
        return open(row,semesters,traceId,UUID.randomUUID().toString());
    }
    public synchronized Context open(Snapshot row, Set<String> semesters, String traceId, String requestId) {
        return open(row,semesters,traceId,requestId,row.semester());
    }
    public synchronized Context open(Snapshot row,Set<String> semesters,String traceId,String requestId,String writeSemester) {
        if (properties.getLangchain().getServiceKey().length() < 32)
            throw new BusinessException(4105, "v3服务凭据未配置");
        active.values().removeIf(context -> context.deadline.isBefore(Instant.now()));
        if (active.size() >= 128) throw new BusinessException(4090, "助手繁忙，请稍后重试");
        UserSession actor = AuthContext.get();
        if (actor == null || actor.getUserId() == null || row.actor() != actor.getUserId())
            throw new BusinessException(4010, "请先登录");
        Context context = new Context(row, copy(actor), Set.copyOf(semesters), traceId, requestId,writeSemester);
        active.put(context.ref, context);
        return context;
    }

    public synchronized void close(Context context) { active.remove(context.ref, context); }

    public synchronized Context require(String ref) {
        Context context = active.get(ref);
        if (context == null || !context.deadline.isAfter(Instant.now()))
            throw new BusinessException(4091, "工具请求已失效");
        if(runs!=null)runs.assertSnapshotActive(context.snapshot);
        conversations.assertActive(context.snapshot);
        return context;
    }

    @Override public UserSession authenticate(String key, String ref) {
        String configured = properties.getLangchain().getServiceKey();
        if (configured.length() < 32 || key == null || !MessageDigest.isEqual(configured.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8)))
            throw new BusinessException(4010, "internal authentication required");
        return copy(require(ref).actor);
    }

    public boolean acquireTool() { return toolCapacity.tryAcquire(); }
    public void releaseTool() { toolCapacity.release(); }

    private static UserSession copy(UserSession source) {
        var result = new UserSession(); result.setUserId(source.getUserId()); result.setUsername(source.getUsername());
        result.setDisplayName(source.getDisplayName()); result.setRoles(new HashSet<>(source.getRoles())); return result;
    }

    public static final class Context {
        public final String ref = UUID.randomUUID() + "-" + UUID.randomUUID();
        public final String requestId;
        public final Instant deadline = Instant.now().plusSeconds(90);
        public final Snapshot snapshot;
        public final Set<String> semesters;
        public final String traceId;
        public final String writeSemester;
        private final UserSession actor;
        private final Map<String,Map<String,Object>> evidence = new LinkedHashMap<>();
        private final Map<String,Source> sources = new HashMap<>();
        private final Map<String,Set<String>> dependencyGroups = new HashMap<>();
        private final Map<String,String> observedObjects = new HashMap<>();
        private final Map<String,ObservedRow> observedRows = new LinkedHashMap<>();
        private final Map<String,ChangeCandidate> candidates = new LinkedHashMap<>();
        private final List<ToolObservation> observations = new ArrayList<>();
        private final List<Map<String,Object>> identityGuards = new ArrayList<>();
        private final List<Map<String,Object>> confirmedIdentities = new ArrayList<>();
        private final Map<String,ReplyFact> replyFacts = new LinkedHashMap<>();
        public record ReplyFact(String ref,String kind,String text,List<String> evidenceRefs,String sourceRef,String rowRef,String semester) {
            public ReplyFact {evidenceRefs=List.copyOf(evidenceRefs);}
            public Map<String,Object> modelValue(){var map=new LinkedHashMap<String,Object>();map.put("fact_ref",ref);map.put("kind",kind);map.put("text",text);map.put("evidence_refs",evidenceRefs);map.put("row_ref",rowRef);return map;}
        }
        synchronized ReplyFact replyFact(String kind,String text,List<String> proofs,String source,String row,String semester) {
            String ref="fact:"+UUID.nameUUIDFromBytes((kind+text+proofs+source+row).getBytes(StandardCharsets.UTF_8));
            var fact=new ReplyFact(ref,kind,text,proofs,source,row,semester);if(replyFacts.size()<96)replyFacts.put(ref,fact);return fact;
        }
        public synchronized ReplyFact requireReplyFact(String ref) {
            var fact=replyFacts.get(ref);
            if(fact==null || !fact.evidenceRefs().stream().allMatch(this::hasEvidence)
                    || fact.sourceRef()!=null && !hasSource(fact.sourceRef())
                    || fact.rowRef()!=null && !hasRow(fact.rowRef())
                    || identityBlocked(fact.semester()) && !fact.kind().equals("identity_question"))
                throw new BusinessException(4402,"回复引用的事实已失效，请重新读取");
            return fact;
        }
        public synchronized List<ReplyFact> replyFacts(){return replyFacts.values().stream().filter(f->{try{requireReplyFact(f.ref());return true;}catch(BusinessException ignored){return false;}}).toList();}
        public com.icss.backend.modules.schedule.dto.ScheduleSaveRequest optimizationWorkbench;
        record OptimizationScope(Mode mode, Set<Long> courseIds) {}
        final Map<String,OptimizationScope> optimizationScopes=new ConcurrentHashMap<>();
        public Map<String,Object> optimizationTask=Map.of();
        public Map<String,Object> optimizationSelection=Map.of();
        private String userInput = "";
        private final Map<String,Set<String>> requestedSources=new HashMap<>();
        private boolean positiveSourceMention(int start) {
            int boundary=-1;for(char delimiter:new char[]{'，','。','；',';','\n','!','！','?','？'})boundary=Math.max(boundary,userInput.lastIndexOf(delimiter,start));
            String prefix=userInput.substring(boundary+1,start);
            int correction=Math.max(prefix.lastIndexOf("而是"),Math.max(prefix.lastIndexOf("改成"),prefix.lastIndexOf("改为")));
            if(correction>=0)prefix=prefix.substring(correction+2);
            return !java.util.regex.Pattern.compile("(?:不要|别|不是|不读|不看|而非|排除|不使用|勿).{0,12}$").matcher(prefix).find();
        }
        private boolean positiveSourceLiteral(String literal) {
            int index=userInput.indexOf(literal);while(index>=0){if(positiveSourceMention(index))return true;index=userInput.indexOf(literal,index+literal.length());}return false;
        }
        private boolean namedDraftMention(String name) {
            String quoted=java.util.regex.Pattern.quote(name);
            var matcher=java.util.regex.Pattern.compile("[《“\\\"]"+quoted+"[》”\\\"]|(?:方案|草稿)(?:名称|名为|叫|为|：|:)?\\s*"+quoted+"|"+quoted+"(?:方案|草稿)|(?:看看|查看|读取|分析|比较|对比|查询|使用|用|[和与、])\\s*"+quoted+"(?=$|[，。；,;和与、]|的(?:课表|排课|安排))").matcher(userInput);
            while(matcher.find())if(positiveSourceMention(matcher.start()))return true;
            return false;
        }
        private Set<String> explicitDraftPositions() {
            var positions=new LinkedHashSet<String>();
            var matcher=java.util.regex.Pattern.compile("(?:方案|草稿)(?:位置|槽位|槽)?\\s*第?\\s*([1-3一二三])|(?:第|编号)\\s*([1-3一二三])\\s*(?:那|这)?\\s*(?:个|份|号)?\\s*(?:方案|草稿)|([1-3一二三])\\s*号\\s*(?:方案|草稿)").matcher(userInput);
            while(matcher.find())if(positiveSourceMention(matcher.start())) {
                String value=matcher.group(1)!=null?matcher.group(1):matcher.group(2)!=null?matcher.group(2):matcher.group(3);positions.add("draft:"+position(value));
                var tail=java.util.regex.Pattern.compile("\\G\\s*[、和与及或]\\s*([1-3一二三])").matcher(userInput);tail.region(matcher.end(),userInput.length());
                while(tail.find())positions.add("draft:"+position(tail.group(1)));
            }return positions;
        }
        private int position(String value){return switch(value){case "1","一"->1;case "2","二"->2;default->3;};}
        public synchronized String userInput(){return userInput;}
        public synchronized boolean requestsOnlyCourse(String name) {
            return name!=null && !name.isBlank() && userInput.contains(name)
                    && java.util.regex.Pattern.compile("(?:只|仅|其余|其它|其他).{0,20}(?:把|告诉|显示|列|收起|隐藏|不要|不看|先放)").matcher(userInput).find();
        }
        public synchronized Map<String,Object> presentationConstraints() {
            boolean listOnly=userInput.contains("空闲工作日") && java.util.regex.Pattern.compile("(?:只|仅)(?:需要|要|需|想|请)?(?:列出|列|显示|展示).{0,20}工作日").matcher(userInput).find();
            boolean noAdvice=listOnly || java.util.regex.Pattern.compile("(?:不要|不用|无需|不需要|不再|别).{0,6}(?:建议|推荐)").matcher(userInput).find();
            return Map.of("list_free_workdays_only",listOnly,"advice_allowed",!noAdvice);
        }
        public synchronized void sourceGuide(Map<String,Object> guide) {
            if(guide==null || !(guide.get("source_catalog") instanceof List<?> catalogs))return;
            Set<String> explicit=explicitDraftPositions();
            for(Object entry:catalogs)if(entry instanceof Map<?,?> catalog && catalog.get("semester_code") instanceof String code
                    && catalog.get("sources") instanceof List<?> items) {
                var requested=new LinkedHashSet<>(explicit);
                for(Object entrySource:items)if(entrySource instanceof Map<?,?> source && source.get("name") instanceof String name
                        && "draft".equals(source.get("source"))
                        && name.length()>=2 && namedDraftMention(name))requested.add("draft:"+source.get("draft_slot"));
                if(List.of("已保存课表","保存课表","当前课表","保存版本","保存版","保存表","原课表","原表").stream().anyMatch(this::positiveSourceLiteral))requested.add("saved:0");
                if(List.of("最新方案","已发布方案","已发布的方案","最新求解","刚求解","刚排完","排课结果").stream().anyMatch(this::positiveSourceLiteral))requested.add("latest_plan:0");
                if(!requested.isEmpty())requestedSources.put(code,Set.copyOf(requested));
            }
        }
        public synchronized boolean sourceAllowed(String code,String kind,int slot){return !requestedSources.containsKey(code) || requestedSources.get(code).contains(kind+":"+slot);}
        public synchronized Map<String,Set<String>> requestedSources(){return Map.copyOf(requestedSources);}
        public synchronized void beginIdentityChecks(String input,Object previous) {
            userInput=Objects.toString(input,"");
            if(previous instanceof Collection<?> items)for(Object item:items)if(item instanceof Map<?,?> old
                    && old.get("semester_code") instanceof String code && semesters.contains(code)
                    && old.get("entity_type") instanceof String type && Set.of("class","teacher","course").contains(type)
                    && old.get("query") instanceof String query && query.length()<=100
                    && old.get("candidates") instanceof List<?> names) {
                if(identityGuards.size()<8)identityGuards.add(Map.of("semester_code",code,"entity_type",type,"query",query,"candidates",List.copyOf(names)));
            }
        }
        synchronized void confirmIdentity(String code,String type,String canonicalName) {
            confirmedIdentities.add(Map.of("semester_code",code,"entity_type",type,"canonical_name",canonicalName));
            identityGuards.removeIf(guard->code.equals(guard.get("semester_code")) && type.equals(guard.get("entity_type")));
        }
        public synchronized List<Map<String,Object>> confirmedIdentities(){return List.copyOf(confirmedIdentities);}
        public synchronized void unresolvedIdentity(String code,String type,String query,List<String> candidates) {
            if(identityGuards.size()<8 && identityGuards.stream().noneMatch(g->code.equals(g.get("semester_code")) && type.equals(g.get("entity_type")) && query.equals(g.get("query"))))
                identityGuards.add(Map.of("semester_code",code,"entity_type",type,"query",query,"candidates",candidates.stream().filter(Objects::nonNull).distinct().limit(20).toList()));
            // Earlier broad/candidate reads cannot fill the gap left by an unresolved target.
            sources.values().stream().map(Source::domain).filter(domain->domain.startsWith(code+":")).distinct().toList().forEach(this::invalidateDomain);
        }
        public synchronized boolean identityBlocked(String code) {return identityGuards.stream().anyMatch(g->code.equals(g.get("semester_code")));}
        public synchronized List<Map<String,Object>> identityGuards(){return List.copyOf(identityGuards);}
        private int reads;
        private int gatewayAttempts;
        private Map<String,Object> resumedQuery=Map.of();
        private Map<String,Object> nativeTaskClass=Map.of();
        Map<String,Object> pageFocus = Map.of();
        Set<Long> pickedPoolIds = Set.of();
        String pickedPoolClass = "";

        void checkFocusedRow(ObservedRow row) {
            if (!pageFocus.containsKey("day")) return;
            if (!Objects.equals(pageFocus.get("course_id"), row.courseId()) ||
                    !Objects.equals(pageFocus.get("day"), row.day()) ||
                    !Objects.equals(pageFocus.get("start"), row.startPeriod()) ||
                    !Objects.equals(pageFocus.get("span"), row.periodCount()) ||
                    !Objects.equals(pageFocus.get("semester_code"), row.scope().get("semester_code")) ||
                    !"saved".equals(row.scope().get("source")))
                throw new BusinessException(4002, "该课节与选中的位置不一致，请重新选择课节");
        }

        private Map<String,Object> selectedSlot=Map.of();
        private Map<String,Object> rememberedTaskSelection=Map.of();
        public synchronized void rememberTaskSelection(Map<String,Object> value){rememberedTaskSelection=Map.copyOf(value);}
        public synchronized Map<String,Object> rememberedTaskSelection(){return rememberedTaskSelection;}
        public synchronized void selectSlot(Map<String,Object> value){selectedSlot=Map.copyOf(value);}
        public synchronized Map<String,Object> selectedSlot(){return selectedSlot;}
        synchronized void retainTaskClass(String code,String name){nativeTaskClass=Map.of("semester_code",code,"class_name",name);}
        public synchronized Map<String,Object> nativeTaskClass(){return nativeTaskClass;}
        public synchronized void resumeQuery(Map<String,Object> query){resumedQuery=Map.copyOf(query);}
        public synchronized boolean resumingQuery(){return !resumedQuery.isEmpty();}
        public synchronized com.fasterxml.jackson.databind.JsonNode resumedArguments(com.fasterxml.jackson.databind.JsonNode args) {
            if(resumedQuery.isEmpty())return args;
            boolean observedExpansion=args.path("course_id").isIntegralNumber() && args.path("class_name").asText().isBlank()
                    && observedRows.values().stream().anyMatch(row->Objects.equals(row.courseId(),args.path("course_id").longValue())
                    && Objects.equals(row.scope().get("semester_code"),resumedQuery.get("semester_code"))
                    && Objects.equals(row.className(),resumedQuery.get("class_name")) && hasSource(row.sourceRef()));
            var copy=args.deepCopy();if(copy instanceof com.fasterxml.jackson.databind.node.ObjectNode object)for(var entry:resumedQuery.entrySet())
                if(observedExpansion && entry.getKey().equals("class_name"))continue;else
                if(entry.getValue() instanceof Number number)object.put(entry.getKey(),number.intValue());else object.put(entry.getKey(),Objects.toString(entry.getValue()));
            if(copy instanceof com.fasterxml.jackson.databind.node.ObjectNode object && resumedQuery.get("course_name") instanceof String name && !name.isBlank()
                    && object.path("course_id").isIntegralNumber() && observedRows.values().stream().noneMatch(row->Objects.equals(row.courseId(),object.path("course_id").longValue()) && hasSource(row.sourceRef())))
                object.remove("course_id"); // Confirming a course name did not choose one of its teaching tasks.
            return copy;
        }
        public synchronized void cancelQuery(){identityGuards.clear();sources.clear();replyFacts.clear();evidence.values().removeIf(e->!"runtime_context".equals(e.get("kind")));observedRows.clear();candidates.clear();}
        public synchronized void attemptedTool(){gatewayAttempts++;}
        public synchronized boolean hasToolAttempts(){return gatewayAttempts>0 || reads>0;}
        private Context(Snapshot row, UserSession actor, Set<String> semesters, String trace, String requestId,String writeSemester) {
            this.requestId=requestId;
            this.writeSemester=writeSemester;
            this.snapshot = row; this.actor = actor; this.semesters = semesters; this.traceId = trace;
        }
        public synchronized void countRead(String tool) {
            if (!TOOLS.contains(tool)) throw new BusinessException(4030, "工具未开放");
            if (++reads > 8) throw new BusinessException(4030, "工具调用达到上限");
        }
        public synchronized String source(String domain, String descriptor, String version, String previous) {
            if (previous != null) {
                Source old = sources.get(previous);
                if (old == null || !old.domain.equals(domain) || !old.descriptor.equals(descriptor)) throw new RuntimeToolArgumentException(RuntimeToolArgumentException.Reason.SOURCE_SCOPE_MISMATCH);
                if (!old.version.equals(version)) {
                    invalidateDomain(domain);
                    return null;
                }
                return previous;
            }
            // Even if the model omits source_ref, never mix versions of one saved timetable.
            if(sources.values().stream().anyMatch(source->source.domain.equals(domain) && !source.version.equals(version))) {
                invalidateDomain(domain);
                return null;
            }
            for (var item : sources.entrySet())
                if (item.getValue().equals(new Source(domain,descriptor,version))) return item.getKey();
            String ref = "source:" + UUID.randomUUID(); sources.put(ref, new Source(domain,descriptor,version)); return ref;
        }
        public synchronized boolean observeObject(String domain,String version) {
            String old=observedObjects.get(domain);
            if(old!=null && !old.equals(version)) {invalidateDomain(domain);observedObjects.put(domain,version);return false;}
            observedObjects.put(domain,version);return true;
        }
        public synchronized void linkDomains(String first,String second) {
            Set<String> combined=new HashSet<>(dependencyGroups.getOrDefault(first,Set.of(first)));
            combined.addAll(dependencyGroups.getOrDefault(second,Set.of(second)));
            Set<String> group=Set.copyOf(combined);group.forEach(domain->dependencyGroups.put(domain,group));
        }
        public synchronized boolean invalidateDomain(String domain) {
            Set<String> expired=new HashSet<>();
            sources.forEach((ref,source)->{if(dependencyGroups.getOrDefault(domain,Set.of(domain)).contains(source.domain))expired.add(ref);});
            expired.forEach(sources::remove);
            observedRows.values().removeIf(row->expired.contains(row.sourceRef()));
            candidates.values().removeIf(candidate->expired.contains(candidate.sourceRef()));
            evidence.values().removeIf(item->expired.contains(item.get("source_ref")));
            evidence.values().removeIf(item->item.get("source_refs") instanceof Collection<?> refs && refs.stream().anyMatch(expired::contains));
            dependencyGroups.getOrDefault(domain,Set.of(domain)).forEach(observedObjects::remove);
            return !expired.isEmpty();
        }
        public synchronized String register(Map<String,Object> description) {
            if(description.get("source_ref") instanceof String source && !sources.containsKey(source))
                throw new BusinessException(4091,"来源已失效");
            if(description.get("source_refs") instanceof Collection<?> refs && refs.stream().anyMatch(ref->!(ref instanceof String) || !sources.containsKey(ref)))
                throw new BusinessException(4091,"比较来源已失效");
            if (evidence.size() >= 24) throw new BusinessException(4002, "证据数量达到上限");
            String ref = "ev:" + UUID.randomUUID();
            Map<String,Object> item = new LinkedHashMap<>(description); item.put("evidence_ref", ref);
            evidence.put(ref, Collections.unmodifiableMap(item)); return ref;
        }
        public synchronized boolean hasEvidence(String ref) { return evidence.containsKey(ref); }
        public synchronized boolean hasSource(String ref) { return sources.containsKey(ref); }
        /** Frozen native results, never facts echoed by the model or a later database reread. */
        public synchronized void remember(String tool,com.fasterxml.jackson.databind.JsonNode arguments,com.fasterxml.jackson.databind.JsonNode result) {
            if(!TOOLS.contains(tool) || observations.size()>=16 || result==null || !result.isObject())return;
            var scope=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
            if(arguments!=null && arguments.isObject())for(String key:List.of("semester_code","source","draft_slot","class_name","teacher_name","course_name","course_id","day","cursor","limit"))
                if(arguments.has(key))scope.set(key,arguments.get(key).deepCopy());
            observations.add(new ToolObservation(tool,scope,result));
        }
        public synchronized void rememberFailure(String tool,com.fasterxml.jackson.databind.JsonNode arguments,String status,String code) {
            var value=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
            value.put("status",status);value.putObject("scope");value.putObject("facts");value.putArray("evidence_refs");
            value.putObject("error").put("code",code);remember(tool,arguments,value);
        }
        public synchronized List<ToolObservation> observations() {
            return observations.stream().filter(item->{
                for(var ref:item.result.path("evidence_refs"))if(!hasEvidence(ref.asText()))return false;
                return true;
            }).toList();
        }
        public synchronized List<String> evidenceRefs() {return List.copyOf(evidence.keySet());}
        public synchronized Map<String,Object> evidenceItem(String ref) {return evidence.get(ref);}
        public record ToolObservation(String tool,com.fasterxml.jackson.databind.JsonNode arguments,com.fasterxml.jackson.databind.JsonNode result) {
            public ToolObservation {arguments=arguments.deepCopy();result=result.deepCopy();}
            @Override public com.fasterxml.jackson.databind.JsonNode arguments(){return arguments.deepCopy();}
            @Override public com.fasterxml.jackson.databind.JsonNode result(){return result.deepCopy();}
        }
        /** References identify observed saved/draft rows, never solver Lesson IDs. */
        public synchronized String registerRow(String sourceRef,Map<String,Object> scope,
                com.icss.backend.modules.schedule.dto.PlacementDTO row,
                com.icss.backend.modules.system.dto.ScheduleRules rules) {
            Source source=sources.get(sourceRef);
            String kind=Objects.toString(scope.get("source"),"");
            String domain=Objects.toString(scope.get("semester_code"),"")+":"+kind
                    +("draft".equals(kind)?":"+scope.get("draft_slot"):"");
            if(source==null || !Set.of("saved","draft","latest_plan").contains(kind) || !source.domain.equals(domain))
                throw new BusinessException(4030,"课节引用缺少有效课表来源");
            if(rules==null || rules.periodCounts()==null || row.getCourseId()==null || row.getCourseId()<=0 || row.getStartUnit()==null || row.getStartUnit()<1
                    || row.getSpan()==null || row.getSpan()<1 || row.getDay()==null || row.getClassName()==null || row.getClassName().isBlank()
                    || !Set.of("周一","周二","周三","周四","周五","周六","周日").contains(row.getDay())
                    || (long)row.getStartUnit()+row.getSpan()-1>rules.totalPeriods())
                return null; // Invalid descriptive rows must never become actionable references.
            var observation=new ObservedRow(sourceRef,source.version,Collections.unmodifiableMap(new LinkedHashMap<>(scope)),
                    row.getId(),row.getCourseId(),row.getClassName(),row.getDay(),row.getStartUnit(),row.getSpan(),rules);
            for(var item:observedRows.entrySet())if(item.getValue().equals(observation))return item.getKey();
            if(observedRows.size()>=800)throw new BusinessException(4002,"本轮可引用课节数量达到上限");
            String ref="row:"+UUID.randomUUID();observedRows.put(ref,observation);return ref;
        }
        public synchronized boolean hasRow(String rowRef) {
            var row=observedRows.get(rowRef);return row!=null && sources.containsKey(row.sourceRef());
        }
        public synchronized ObservedRow requireRow(String sourceRef,String rowRef) {
            ObservedRow row=observedRows.get(rowRef);
            if(!sources.containsKey(sourceRef) || row==null || !row.sourceRef().equals(sourceRef))
                throw new RuntimeToolArgumentException(RuntimeToolArgumentException.Reason.ROW_SOURCE_MISMATCH);
            return row;
        }
        public synchronized List<ObservedRow> observedCourseRows(String sourceRef,Long courseId) {
            if(!sources.containsKey(sourceRef))throw new BusinessException(4030,"课表来源已失效");
            return observedRows.values().stream().filter(row->row.sourceRef().equals(sourceRef)
                    && row.courseId().equals(courseId)).toList();
        }
        public record ObservedRow(String sourceRef,String sourceVersion,Map<String,Object> scope,
                                  Long placementId,Long courseId,String className,String day,
                                  int startPeriod,int periodCount,
                                  com.icss.backend.modules.system.dto.ScheduleRules rules) { }
        public record ChangeCandidate(String sourceRef,String sourceVersion,String inputJson,String actionJson,String summary,String evidenceRef) { }
        synchronized String registerCandidate(ChangeCandidate candidate) {
            if(!sources.containsKey(candidate.sourceRef()) || !sources.get(candidate.sourceRef()).version.equals(candidate.sourceVersion()))
                throw new BusinessException(4091,"候选来源已失效");
            if(candidates.size()>=8)throw new BusinessException(4002,"本轮候选数量达到上限");
            String ref="candidate:"+UUID.randomUUID();candidates.put(ref,candidate);return ref;
        }
        public synchronized ChangeCandidate requireCandidate(String ref) {
            var candidate=candidates.get(ref);
            if(candidate==null || !sources.containsKey(candidate.sourceRef()))throw new BusinessException(4030,"候选无效，请重新校验");
            return candidate;
        }
        public synchronized List<Map<String,Object>> evidence(List<String> refs) {
            return refs.stream().map(evidence::get).filter(Objects::nonNull).toList();
        }
        private record Source(String domain,String descriptor,String version) { }
    }
}
