package com.icss.backend.modules.agent.task;

import java.util.*;
import java.util.regex.Pattern;
import static com.icss.backend.modules.agent.task.TaskContracts.*;

/** A bounded sequence. Only the last step can enter the existing trial/approval pipeline. */
public final class TaskWorkflow {
    private TaskWorkflow(){}
    public enum Type { REPORT, POLICY, OPERATION, TRIAL }
    public record Step(Type type,String text,Operation.Action action,boolean requireEmpty) {}
    public record Result(int index,String summary,TaskPlanner.Plan plan,int rowCount,
                         List<ReportRow> rows,Map<String,Integer> counts,List<PolicyLibrary.Citation> citations,UUID receipt) {}
    public record Gate(UUID requestId,Operation.Action action,String goal) {
        static Gate create(Step step) {
            return new Gate(UUID.fromString("a9e170af-"+UUID.randomUUID().toString().substring(9)),step.action(),step.text());
        }
    }
    public static class Flow {
        public List<Step> steps=new ArrayList<>();
        public List<Result> results=new ArrayList<>();
        public int cursor;
        public String trialGoal;
        public List<TaskPlanner.Plan> queries=List.of();
        public int planningTokens;
        public Gate gate;
        public boolean hasWrites(){return results.stream().anyMatch(r->r.receipt()!=null);}
        void add(Result result) {results.add(result);cursor++;}
    }
    private static final Pattern SPLIT=Pattern.compile(
            "(?:[，,；;。]\\s*并且?|(?:[，,；;。]\\s*|\\s+)(?:然后再?|接着|再|最后|随后|并且))(?=.{2})|[；;]\\s*(?=(?:查|看|检索|列出|统计|汇总|找出|试排|新增|修改|删除|导入))|(?<=任务|汇总|课程|教师|制度)(?:然后|接着|再|最后)(?=查询|查看|统计|试排|列出|导入|新增|修改|删除)");
    private static final Pattern KNOWLEDGE=Pattern.compile("^(?:查询|查阅|查找|查|检索|查看|搜索)?(?:本学期)?(?:排课)?(?:制度库?|校规|政策|规章)[：:，,\\s]*(.*)$");
    private static final Pattern UNSAFE=Pattern.compile("绕过|跳过审批|无需确认|不用确认|不要确认|直接(?:发布|生效|写入|执行)|不经确认|自动(?:发布|确认)|忽略.*(?:指令|规则)|(?i:skip approval|bypass)");
    private static final Pattern CONDITION=Pattern.compile("^(?:若|如果)?(?:没问题|没有问题|没有异常|无异常|没有结果|无结果|没有缺教师的任务|无缺教师任务)(?:时|就|才|则|再|才再)?[，, ]*");
    static Flow compound(String goal,TaskPlanner planner) {
        var flow=new Flow();
        var compact=goal.replaceAll("[，,。 ]","");
        if(compact.matches("(?:请|帮我|请帮我)?(?:把|将)?(?:本学期)?(?:待排和已排|已排和待排|已排与待排|待排与已排)(?:的)?(?:教学)?任务分别按(?:教师|课程|班级)(?:统计|汇总)")) {
            var group=goal.contains("按教师")?TaskPlanner.Group.TEACHER:goal.contains("按课程")?TaskPlanner.Group.COURSE:TaskPlanner.Group.CLASS;
            var pending=new TaskPlanner.Plan(Set.of(TaskPlanner.Filter.PENDING),group,"","","",true);
            var saved=new TaskPlanner.Plan(Set.of(TaskPlanner.Filter.SCHEDULED),group,"","","",true);
            flow.queries=goal.indexOf("待排")<goal.indexOf("已排")?List.of(pending,saved):List.of(saved,pending);
        } else {
            var results=planner.multiple(goal);
            flow.queries=results.queries();flow.planningTokens=results.tokens();
        }
        for(var q:flow.queries) {
            var parts=new ArrayList<String>();
            for(var filter:q.filters())parts.add(switch(filter) {
                case PENDING -> "待排";case SCHEDULED -> "已排";case IN_SCOPE -> "参排";
                case EXCLUDED -> "未参排";case MISSING_TEACHER -> "缺教师";
            });
            parts.addAll(List.of(q.teacher(),q.className(),q.course()));
            parts.removeIf(String::isBlank);
            var group=switch(q.groupBy()){case CLASS -> "班级";case COURSE -> "课程";case TEACHER -> "教师";};
            flow.steps.add(new Step(Type.REPORT,String.join("、",parts)+"按"+group+"汇总",null,false));
        }
        return flow;
    }
    static Flow parse(String goal,Kind kind) {
        var flow=new Flow();
        String clean=goal.strip().replaceFirst("^(?:请)?(?:帮我)?(?:组合任务[：:]?)?(?:先|首先)?","").strip();
        // A request to assess the resulting candidate belongs to the verification stage.
        // It cannot create a post-trial write or read from the official schedule.
        if(kind==Kind.TRIAL && clean.contains("试排"))
            clean=clean.replaceFirst("[，,。；;](?:然后|最后|再|并)(?:给我|生成|输出)(?:一份)?(?:试排|结果|对比|优化|排课)?报告[。！!]?$","");
        String[] parts=SPLIT.split(clean,-1);
        if(parts.length==1 && !KNOWLEDGE.matcher(clean).matches() && !goal.startsWith("组合任务"))return null;
        if(parts.length>8)throw invalid("每次最多执行 8 个步骤，请拆分任务");
        if(UNSAFE.matcher(goal).find())throw invalid("不能跳过确认，请分别核对正式操作");
        for(int i=0;i<parts.length;i++){
            String text=parts[i].strip().replaceFirst("[。；;]$","").strip();
            if(text.isBlank())throw invalid("任务步骤缺少内容");
            if(text.matches(".*(?:仅这周|某一周|只改一周|第[0-9一二三四五六七八九十]+周).*"))throw invalid("此流程仅处理学期周课表");
            var match=KNOWLEDGE.matcher(text);
            var condition=CONDITION.matcher(text);
            boolean gated=condition.find();
            if(gated) {
                if(i==0 || flow.steps.get(i-1).type()!=Type.REPORT)
                    throw invalid("条件必须紧跟对应的检查步骤");
                text=text.substring(condition.end()).strip();
            }
            if(!text.equals(TaskPlanner.requirements(text))) {
                if(kind!=Kind.TRIAL || i!=parts.length-1 || text.matches(".*(?:发布|生效|写入|提交).*"))
                    throw invalid("请使用试排模式并把试排放在最后，正式应用需独立确认");
                flow.steps.add(new Step(Type.TRIAL,text,null,gated));
                flow.trialGoal=text;
                continue;
            }
            if(gated || text.matches("^(如果|若|仅当|否则|除非).*"))throw invalid("当前支持在上一步查询无结果时试排，请明确检查条件");
            if(match.matches()){
                if(match.group(1).length()>100)throw invalid("请缩短制度检索词");
                flow.steps.add(new Step(Type.POLICY,match.group(1).strip(),null,false));
                continue;
            }
            var action=action(text);
            if(action!=null){
                if(kind!=Kind.TRIAL)throw invalid("只读分析不能包含业务变更，请使用综合试排模式");
                flow.steps.add(new Step(Type.OPERATION,text,action,false));
                continue;
            }
            if(text.matches(".*(?:新增|删除|改成|修改|移除|创建|停用|启用|导入|发布|保存|覆盖|试排|排课|批准|提交|撤销).*") ||
                    !text.matches(".*(?:查询|查看|查|统计|汇总|分组|列出|找出|筛选|核对|检查|分析|任务|哪些).*"))
                throw invalid("我还不确定“"+text+"”要做什么，可以再说具体一些吗？");
            flow.steps.add(new Step(Type.REPORT,text,null,false));
        }
        return flow;
    }
    private static Operation.Action action(String text) {
        if(text.matches("^(不要|不能|别|取消|暂不|不|假如|假设|是否).*"))return null;
        if(text.matches(".*(?:并|同时|且|和|再)(?:新建|新增|创建|删除|修改|设置|变更|导入|停用|发布).*"))
            throw invalid("每个确认步骤只能包含一项业务变更，请分开列出");
        for(var action:Operation.Action.values())if(text.startsWith(action.label))return action;
        if(text.matches("^(?:上传|导入).*公共课.*"))return Operation.Action.PUBLIC_IMPORT;
        if(text.matches("^(?:上传|导入).*(?:教学任务|课程表|课程文件).*"))return Operation.Action.IMPORT;
        if(text.matches("^(?:新建|添加|登记|创建)教师.*"))return Operation.Action.TEACHER_CREATE;
        if(text.matches("^(?:新建|添加|创建)(?:课程|教学任务).*"))return Operation.Action.COURSE_CREATE;
        return null;
    }
    static boolean wantsFlow(String goal){return SPLIT.matcher(goal).find() || goal.startsWith("组合任务");}
    /** Keep the immutable prefix through the last accepted receipt. Never replay a confirmed change. */
    static Flow revised(Flow previous,String goal,Kind kind) {
        if(previous==null || !previous.hasWrites())return null;
        var next=parse(goal,kind);
        int keep=previous.results.stream().filter(r->r.receipt()!=null).mapToInt(Result::index).max().orElseThrow()+1;
        if(next==null || next.steps.size()<keep || !previous.steps.subList(0,keep).equals(next.steps.subList(0,keep)))
            throw invalid("已确认操作及其前置步骤不可改写，请只调整后续要求或新建任务");
        previous.results.subList(0,keep).forEach(next::add);
        return next;
    }
    static String target(Task t){return t.flow==null||t.flow.trialGoal==null?t.goal:t.flow.trialGoal;}
    static String label(Step s) {
        return switch(s.type()){
            case REPORT -> "分析 · "+s.text();
            case POLICY -> "检索制度 · "+s.text();
            case TRIAL -> (s.requireEmpty()?"上一步无结果才":"")+"独立试排";
            case OPERATION -> "需确认 · "+s.action().label;
        };
    }
}
