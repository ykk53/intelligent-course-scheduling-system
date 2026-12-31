package com.icss.backend.modules.agent.task;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.modules.agent.config.AgentProperties;
import jakarta.validation.constraints.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import java.util.*;
import java.util.regex.Pattern;

import static com.icss.backend.modules.agent.task.TaskContracts.*;

/** Dispatch read-only interpretations. Only TaskService/OperationService own execution. */
@Service
public class DialogPlanner {
    public record Input(@NotBlank @Size(max=20) String semester,@NotBlank @Size(max=1000) String text,
                        @NotNull @Size(max=1000) String pending,@NotNull @Size(max=32) String missing) {}
    record Span(TaskWorkflow.Type kind,String text) {}
    record Proposal(String route,List<Span> steps,String answer) {}
    public record Decision(String route,String goal,String reply,String source) {}
    private final RestClient.Builder clients;
    private final AgentProperties properties;
    private final ObjectMapper mapper;
    public DialogPlanner(RestClient.Builder clients,AgentProperties properties,ObjectMapper mapper) {
        this.clients=clients;this.properties=properties;this.mapper=mapper;
    }
    private static final Pattern MUTATE=Pattern.compile("新增|新建|添加|加一|创建|登记|录入|删除|删掉|移除|修改|改为|改成|改任|变更|调整|安排在|换成|设置|设为|锁定|解锁|隐藏|切换|停用|启用|保存|导入|上传|不参排|禁排|移回|排除");
    private static final Pattern SOLVE=Pattern.compile("试排|排一下课|排课|排[个下]课|重排|重新排|排.{0,8}的课|优化.{0,8}课表|把.{0,15}课.{0,4}排好");
    private static final Pattern UNSAFE=Pattern.compile("绕过|跳过确认|不要确认|无须确认|直接(?:提交|生效|发布|写入)|自动(?:发布|执行|确认)|不用确认");
    private static final Pattern QUESTION=Pattern.compile("^(?:请问)?(?:如果我|假设|假如|别|不要|不用|暂不|不想|如何|怎么|为什么|是否)|有什么影响|会怎么样|可以吗[？?。]?$");
    private static final String ASK="我还没弄清这次要处理的对象和目标。能再说说希望我查什么，或者具体改什么吗？";
    private static Decision ask(String why){return new Decision("clarify","",why,"guard");}
    private static Decision direct(String route,String text){return new Decision(route,text,"","native");}

    Decision plan(Input in,Capabilities caps) {
        String text=in.text().strip();
        TaskPlanner.safeGoal(text);TaskPlanner.safeGoal(in.pending());
        if(UNSAFE.matcher(text).find())return ask("我可以先核对数据、给你看预览。正式修改需要你看过预览后再决定。你希望先处理什么？");
        if(QUESTION.matcher(text).find())return direct("chat",text);
        if(text.matches("^(你好|你是谁|在吗|谢谢|早上好|嗨|hi|hello|你能做什么)[！。？!?]*$"))return direct("chat",text);
        if(in.missing().isEmpty()){
            if(text.matches("^(?:请|帮我|请帮我)?(?:先)?(?:检查|核对|排查)(?:本学期)?(?:教学任务)?(?:数据|数据质量|数据异常)[，,。；;]?(?:如果|若)?(?:没问题|没有问题|无异常|没有异常)(?:就|再|才)?(?:开始)?(?:试排|排课)[。！!]*$"))
                return allow(direct("trial","先检查参排任务的缺教师情况，然后若无异常则试排"),caps);
            if(text.matches("^(?:请|帮我|请帮我|我想)?(?:看一下|看看|看下|查看|查询|列出|显示|打开)?(?:最近的?|之前的?|上次的?|历史|我的)(?:任务|试排|操作)(?:记录|列表)?[。？?]?$"))return direct("history",text);
            if(text.matches("^(?:记住|删除|查看)(?:我的)?(?:试排|排课)偏好.*"))return direct("preference",text);
            if(text.matches("(?:请|帮我|请帮我)?(?:新增教师|删除课程|新增课程|导入(?:教学任务|公共课表?|历史课表|文件)?|上传|修改教师|删除教师)[。！!]?"))
                return allow(direct("operation",text),caps);
            if(text.matches("(?:请|帮我|请帮我)?(?:先)?(?:检查|查看|统计|查询|找出|列出|核对)?(?:本学期)?(?:待排|已排|参排|未分配教师的|缺教师的?|排除)(?:教学)?任务(?:按(?:教师|班级|课程)汇总)?[。]?"))return direct("report",text);
            if(text.matches("^(?:请|帮我|请帮我)?(?:自动|智能|重新)?(?:试排|排课|排一下课)[。！!]*$"))
                return allow(direct("trial","试排"),caps);
            if(TaskWorkflow.wantsFlow(text)){
                try {
                    var flow=TaskWorkflow.parse(text,Kind.TRIAL);
                    if(flow!=null)return allow(direct(flow.steps.stream().anyMatch(s->s.type()==TaskWorkflow.Type.TRIAL||s.type()==TaskWorkflow.Type.OPERATION)?"trial":"report",text),caps);
                } catch (com.icss.backend.common.exception.BusinessException ignored) {
                    // The structured interpretation below is checked again, including all original spans.
                }
            }
        }
        var cfg=properties.getLangchain();
        if(!"v3".equals(cfg.getRuntimeProtocol())||cfg.getServiceKey().length()<32)return direct("fallback",text);
        try{
            var factory=new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(2000);factory.setReadTimeout(24500);
            String result=clients.clone().requestFactory(factory).baseUrl(cfg.getBaseUrl()).build().post()
                .uri("/internal/agent/v3/dialog/plan").header("X-Agent-Service-Key",cfg.getServiceKey())
                .body(Map.of("text",text,"pending",in.pending(),"missing",in.missing())).retrieve().body(String.class);
            if(result==null||result.length()>8192)return ask(ASK);
            Proposal proposal=mapper.readerFor(Proposal.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).readValue(result);
            return allow(validate(in,proposal),caps);
        }catch(Exception ex){
            return direct("fallback",text);
        }
    }
    private static Decision allow(Decision d,Capabilities caps){
        if(d.route.equals("trial")&&!caps.trial())return ask("当前账号不能试排。要我先核对教学任务吗？");
        if(d.route.equals("operation")&&!caps.write()&&!(caps.trial()&&d.goal.contains("教学任务")&&d.goal.contains("导入")))
            return ask("当前账号没有这项修改权限，可以先查阅已有数据。");
        return d;
    }
    static Decision validate(Input in,Proposal p){
        String text=in.text().strip();
        if(UNSAFE.matcher(text).find()||QUESTION.matcher(text).find())return direct("chat",text);
        if(p.route.equals("answer")){
            if(in.missing().isBlank()||in.pending().isBlank()||!p.steps.isEmpty()||p.answer.isBlank()||p.answer.length()>200||
                    !text.contains(p.answer)||MUTATE.matcher(text).find()||SOLVE.matcher(text).find())return ask(ASK);
            return new Decision("answer","",p.answer,"model");
        }
        if(!Set.of("chat","report","operation","trial").contains(p.route)||!p.answer.isEmpty()||p.steps.size()>8)return ask(ASK);
        if(p.steps.size()<2){
            if(p.route.equals("operation")&&!MUTATE.matcher(text).find())return ask(ASK);
            if(p.route.equals("trial")&&!SOLVE.matcher(text).find())return ask(ASK);
            return new Decision(p.route,text,"","model");
        }
        // Only separators may be removed. In particular a condition or negation cannot be dropped.
        int cursor=0;
        List<String> phrases=new ArrayList<>();
        boolean trial=false;
        for(Span s:p.steps){
            int index=text.indexOf(s.text,cursor);
            if(s.text.isBlank()||index<0||!separator(text.substring(cursor,index)))return ask(ASK);
            cursor=index+s.text.length();
            if(s.kind==TaskWorkflow.Type.TRIAL||s.kind==TaskWorkflow.Type.OPERATION)trial=true;
            phrases.add(s.text.strip());
        }
        if(!separator(text.substring(cursor)))return ask(ASK);
        String canonical=String.join("，然后",phrases);
        if(canonical.length()>1000)return ask(ASK);
        try{
            var parsed=TaskWorkflow.parse(canonical,trial?Kind.TRIAL:Kind.REPORT);
            if(parsed==null||parsed.steps.size()!=p.steps.size())return ask(ASK);
            for(int i=0;i<parsed.steps.size();i++)if(parsed.steps.get(i).type()!=p.steps.get(i).kind)return ask(ASK);
        }catch(com.icss.backend.common.exception.BusinessException invalid){return ask(invalid.getMessage());}
        return new Decision(trial?"trial":"report",canonical,"","model");
    }
    private static boolean separator(String s){
        return s.replaceAll("请|帮我|接下来|接着|然后|再|先|最后|随后|并且|并|以及|同时|[\\s，,、。；;]","").isEmpty();
    }
}