package com.icss.backend.modules.agent.task;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.agent.task.TaskContracts.*;

/** The model can suggest filters, never values to write, account, semester or executable endpoints. */
@Service
public class TaskPlanner {
    public enum Filter { MISSING_TEACHER, SCHEDULED, PENDING, IN_SCOPE, EXCLUDED }
    public enum Group { CLASS, COURSE, TEACHER }
    public record Plan(Set<Filter> filters,Group groupBy,String teacher,String course,String className,boolean supported) {
        void validate(String goal) {validate(goal,false);}
        void validate(String goal,boolean multi) {
            if(!multi && (goal.contains("待排") || goal.contains("未排")) && goal.contains("已排") && (goal.contains("分别") || goal.contains("每类")))
                throw invalid("请把待排和已排分为两次查询，每次可以按教师、课程或班级汇总");
            if(!supported || filters==null || groupBy==null || filters.contains(Filter.PENDING) && filters.contains(Filter.SCHEDULED)
                    || filters.contains(Filter.EXCLUDED) && (filters.contains(Filter.IN_SCOPE) || filters.contains(Filter.PENDING)))
                throw invalid("暂时无法组合这些条件。可按教师、课程或班级查询参排、待排、已排或缺教师的任务");
            for(String name:List.of(teacher,course,className))
                if(!goal.contains(name))throw invalid("查询对象缺少原文依据，请补充完整名称");
        }
    }
    private final java.util.concurrent.ExecutorService reading=java.util.concurrent.Executors.newFixedThreadPool(2,r->{
        var t=new Thread(r,"agent-report");t.setDaemon(true);return t;
    });
    @jakarta.annotation.PreDestroy void close(){reading.shutdownNow();}
    private final RestClient.Builder clients;
    private final AgentProperties properties;
    private final CourseRepository courses;
    private final ManualScheduleEntryRepository entries;
    private final ObjectMapper mapper;
    public TaskPlanner(RestClient.Builder clients,AgentProperties properties,CourseRepository courses,
                       ManualScheduleEntryRepository entries,ObjectMapper mapper) {
        this.clients=clients;this.properties=properties;this.courses=courses;this.entries=entries;this.mapper=mapper;
    }
    static void safeGoal(String text) {
        if(java.util.regex.Pattern.compile("密码|口令|密钥|令牌|password|secret|token|api.?key|bearer\\s+",java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(text).find())throw invalid("任务目标不能包含口令或密钥，请使用专用表单");
    }
    public Plan plan(String text) {
        safeGoal(text);
        String compact=text.replaceAll("[\\s，。；,：、]","");
        if(compact.equals("检查参排任务的缺教师情况")||compact.matches("(检查|核对|排查)(本学期)?(教学任务)?(数据|数据质量|缺失信息|异常|数据异常)"))
            return new Plan(Set.of(Filter.IN_SCOPE,Filter.MISSING_TEACHER),Group.CLASS,"","","",true);
        if(compact.matches("(找出|列出|查询|检查|查看|统计|核对)?(本学期)?(没有分配教师的|缺教师的?|未分配教师的?)(教学)?任务(按班级汇总)?(定位到原页面)?(先不要修改)?"))
            return new Plan(Set.of(Filter.MISSING_TEACHER),Group.CLASS,"","","",true);
        if(compact.matches("(查询|查看|统计|检查|核对|列出)?(本学期)?(全部|待排|已排|参排|排除)?(教学)?任务(按(教师|班级|课程)(汇总|统计))?")) {
            var filters=compact.contains("待排")?Set.of(Filter.PENDING):compact.contains("已排")?Set.of(Filter.SCHEDULED)
                    :compact.contains("参排")?Set.of(Filter.IN_SCOPE):compact.contains("排除")?Set.of(Filter.EXCLUDED):Set.<Filter>of();
            return new Plan(filters,compact.contains("按教师")?Group.TEACHER:compact.contains("按课程")?Group.COURSE:Group.CLASS,"","","",true);
        }
        var cfg=properties.getLangchain();
        if(!"v3".equals(cfg.getRuntimeProtocol()) || cfg.getServiceKey().length()<32)
            throw invalid("复杂查询需要启用 V3 规划服务。可直接查询“待排任务按班级汇总”或“未分配教师的教学任务”");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);factory.setReadTimeout(30000);
        Plan plan;
        try {
            var body=clients.clone().requestFactory(factory).baseUrl(cfg.getBaseUrl()).build().post()
                    .uri("/internal/agent/v3/tasks/plan").header("X-Agent-Service-Key",cfg.getServiceKey())
                    .body(Map.of("goal",text)).retrieve().body(String.class);
            if(body==null || body.length()>4096)throw new IllegalArgumentException();
            plan=mapper.readerFor(Plan.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).readValue(body);
        } catch(Exception e) {throw invalid("规划服务暂不可用，目标已保留，可稍后重试");}
        plan.validate(text);
        return plan;
    }
    record ReadSteps(List<Plan> queries,int tokens) {}
    ReadSteps multiple(String text) {
        safeGoal(text);
        var cfg=properties.getLangchain();
        if(!"v3".equals(cfg.getRuntimeProtocol()) || cfg.getServiceKey().length()<32)
            throw invalid("复杂并列查询需要 V3。也可使用“先查询待排任务，再查询已排任务”");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);factory.setReadTimeout(30000);
        try {
            var body=clients.clone().requestFactory(factory).baseUrl(cfg.getBaseUrl()).build().post()
                    .uri("/internal/agent/v3/tasks/steps").header("X-Agent-Service-Key",cfg.getServiceKey())
                    .body(Map.of("goal",text)).retrieve().body(String.class);
            if(body==null || body.length()>8192)throw new IllegalArgumentException();
            var result=mapper.readerFor(ReadSteps.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).readValue(body);
            return validateSteps(text,(ReadSteps)result);
        } catch(Exception e) {throw invalid("无法核实全部查询条件，请用“先…，再…”分开列出每项查询");}
    }
    static ReadSteps validateSteps(String goal,ReadSteps result) {
        var queries=result.queries();
        if(queries.size()<2 || queries.size()>6 || new HashSet<>(queries).size()!=queries.size() || result.tokens()<0)
            throw invalid("查询步骤重复或越界");
        for(var query:queries)query.validate(goal,true);
        if(goal.contains("已排") && goal.contains("待排") &&
                (!queries.stream().anyMatch(q->q.filters().contains(Filter.PENDING)) ||
                 !queries.stream().anyMatch(q->q.filters().contains(Filter.SCHEDULED))))throw invalid("需要分别核对已排与待排");
        return result;
    }
    public Report analyze(long semester,Plan plan) {
        var active=courses.findBySemesterIdAndIsActive(semester,1);
        var saved=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester).stream().map(e->e.getCourseId()).collect(Collectors.toSet());
        return aggregate(project(active,saved),plan);
    }
    /** Materialize the immutable projection once under the caller's consistent read.
     * Worker threads never touch entities, session state, repositories or LLMs. */
    List<Report> batch(long semester,List<Plan> plans){
        if(plans.isEmpty()||plans.size()>8)throw invalid("本轮查询范围过大，请缩小范围");
        var active=courses.findBySemesterIdAndIsActive(semester,1);
        var saved=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester).stream().map(e->e.getCourseId()).collect(Collectors.toSet());
        var facts=project(active,saved);
        var jobs=plans.stream().map(plan->java.util.concurrent.CompletableFuture.supplyAsync(()->aggregate(facts,plan),reading)).toList();
        return jobs.stream().map(java.util.concurrent.CompletableFuture::join).toList();
    }
    private static List<ReportRow> project(List<com.icss.backend.modules.course.entity.Course> active,Set<Long> saved){
        var facts=new ArrayList<ReportRow>();
        for(var c:active) {
            var teacher=Objects.toString(c.getTeacherName(),"").trim();
            boolean missing=teacher.isEmpty() || teacher.equalsIgnoreCase("unknown");
            var classes=Arrays.stream(Objects.toString(c.getClassGroup(),"").split(";")).map(String::trim)
                    .filter(v->!v.isEmpty()).distinct().sorted().toList();
            boolean scheduled=saved.contains(c.getId()), scope=WeeklyScheduleScope.includes(c);
            facts.add(new ReportRow(c.getId(),c.getCourseName(),missing?"":teacher,classes,scope,scheduled,
                    Objects.requireNonNullElse(c.getDefaultLessonCount(),0)));
        }
        return List.copyOf(facts);
    }
    static Report aggregate(List<ReportRow> active,Plan plan){
        var rows=new ArrayList<ReportRow>();
        Map<String,Integer> counts=new TreeMap<>();
        for(var c:active){
            String teacher=c.teacher();
            var classes=c.classes();
            boolean scope=c.participating(),scheduled=c.scheduled(),missing=teacher.isEmpty();
            if(!plan.className().isBlank() && !classes.contains(plan.className())
                    || !plan.teacher().isBlank() && !teacher.equals(plan.teacher())
                    || !plan.course().isBlank() && !c.course().equals(plan.course()))continue;
            if(!plan.filters().stream().allMatch(f->switch(f) {
                case MISSING_TEACHER -> missing;
                case SCHEDULED -> scheduled;
                case PENDING -> scope && !scheduled;
                case IN_SCOPE -> scope;
                case EXCLUDED -> !scope;
            }))continue;
            var names=switch(plan.groupBy()) {
                case CLASS -> classes.isEmpty()?List.of("未登记班级"):classes;
                case COURSE -> List.of(c.course());
                case TEACHER -> List.of(missing?"未分配":teacher);
            };
            names.forEach(name->counts.merge(name,1,Integer::sum));
            rows.add(c);
        }
        rows.sort(Comparator.comparingLong(ReportRow::courseId));
        return new Report(plan.groupBy().name(),counts,rows,active.size());
    }
    static TeacherChoice teacherChoice(String goal,List<com.icss.backend.modules.schedule.optimization.OptimizationContracts.TaskFact> catalog) {
        var names=catalog.stream().map(f->f.teacherName()).filter(n->n!=null && !n.isBlank()).distinct().sorted().toList();
        var alias=java.util.regex.Pattern.compile("(?:^|[，,；;。\\s])(?:新增|补充|增加|请让|让)?([\\p{IsHan}]{1,4}老师)").matcher(requirements(goal));
        while(alias.find()) {
            String term=alias.group(1);
            if(names.contains(term))continue;
            var prefix=term.substring(0,term.length()-2);
            var choices=names.stream().filter(n->n.startsWith(prefix)).limit(20).toList();
            if(!choices.isEmpty())return new TeacherChoice(term,choices);
        }
        return null;
    }
    static java.time.LocalDate nextStart(java.time.LocalDate today) {
        int year=today.getYear(),month=today.getMonthValue();
        return month==1?java.time.LocalDate.of(year,2,1):month<9?java.time.LocalDate.of(year,9,1):java.time.LocalDate.of(year+1,2,1);
    }
    static void checkSemester(String goal,com.icss.backend.modules.report.entity.Semester semester,java.time.LocalDate today) {
        if(goal.contains("下学期")) {
            var start=nextStart(today);
            if(!start.equals(semester.getStartDate()))
                throw invalid("下学期预计从 "+start+" 开始，和所选学期不一致。请切换学期或修改完整目标");
        }
        var codes=java.util.regex.Pattern.compile("[0-9]{4}-[0-9]{4}-[12]").matcher(goal);
        while(codes.find())if(!codes.group().equals(semester.getCode()))throw invalid("目标学期与任务绑定的学期不一致，请切换学期");
    }
    static String requirements(String goal) {
        return goal.trim().replaceFirst("^(?:请)?(?:帮我)?(?:完成|进行|安排)?(?:本学期|当前学期|该学期|下学期)?(?:的)?(?:全量|自动|智能)?(?:试排|排课|排一下课|排这学期的课|排下学期的课|排下学期课)(?:[，。；,：:\\s]+|$)","").trim();
    }
}
