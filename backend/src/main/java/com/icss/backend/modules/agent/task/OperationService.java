package com.icss.backend.modules.agent.task;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.optimization.OptimizationInputService;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import jakarta.persistence.EntityManager;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.util.*;
import org.springframework.web.multipart.MultipartFile;
import static com.icss.backend.modules.agent.task.Operation.*;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

@Service
public class OperationService {
    private final TaskService tasks;
    private final TaskRepository actors;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SemesterRepository semesters;
    private final AcademicOperations academic;
    private final DirectoryOperations directory;
    private final ImportWorkspace imports;
    private final OptimizationInputService inputs;
    private final RequirementContextService hashes;
    private final ScheduleRuleService rules;
    private final ImportTrials trials;
    private final RestClient.Builder clients;
    private final AgentProperties properties;
    private final EntityManager entities;
    private final TimetableOperations timetable;
    public OperationService(TaskService tasks,TaskRepository actors,JdbcTemplate db,ObjectMapper json,SemesterRepository semesters,
            AcademicOperations academic,DirectoryOperations directory,ImportWorkspace imports,OptimizationInputService inputs,
            RequirementContextService hashes,ScheduleRuleService rules,ImportTrials trials,RestClient.Builder clients,
            AgentProperties properties,EntityManager entities,TimetableOperations timetable){
        this.timetable=timetable;
        this.tasks=tasks;this.actors=actors;this.db=db;this.json=json;this.semesters=semesters;
        this.academic=academic;this.directory=directory;this.imports=imports;this.inputs=inputs;
        this.hashes=hashes;this.rules=rules;this.trials=trials;this.clients=clients;this.properties=properties;this.entities=entities;
    }
    long access(boolean write,boolean lock){
        var caps=tasks.tools();
        long actor=AuthContext.get().getUserId();
        if(!caps.trial() || write && !caps.write() || !actors.admin(actor,lock))
            throw new BusinessException(4030,"需要有效管理员权限和相应工作台开关");
        return actor;
    }
    List<Tool> tools(){
        access(false,false);
        boolean write=tasks.tools().write();
        return Arrays.stream(Action.values()).filter(a->write || a==Action.IMPORT)
                .map(a->new Tool(a,a.label,a.keys,a.scope())).toList();
    }
    List<Option> targets(Action action,String code){
        access(true,false);
        return switch(action){
            case TEACHER_UPDATE,TEACHER_DELETE,PREFERENCE -> options("SELECT id,name FROM teacher WHERE is_active=1 ORDER BY name,id");
            case USER_UPDATE,USER_DELETE,USER_ROLE -> options("SELECT id,CONCAT(username,' · ',display_name) FROM sys_user ORDER BY id");
            case SEMESTER_CURRENT,SEMESTER_VISIBILITY,SEMESTER_DELETE -> options("SELECT id,code FROM semester WHERE deleted_at IS NULL ORDER BY start_date DESC");
            case PUBLIC_DELETE,IMPORT_LOCK -> timetable.targets(action,code);
            case COURSE_UPDATE,COURSE_DELETE,BINDING,PARTICIPATION,POSITION_SAVE,POSITION_DELETE -> options("""
                    SELECT c.id,CONCAT_WS(' · ',c.course_name,c.teacher_name,c.class_group,c.teaching_class) FROM course c
                    JOIN semester s ON c.semester_id=s.id WHERE s.code=? AND s.deleted_at IS NULL AND c.is_active=1 AND c.public_import_id IS NULL ORDER BY c.id
                    """,code);
            default -> List.of();
        };
    }
    private List<Option> options(String sql,Object... args){return db.query(sql,(r,n)->new Option(r.getLong(1),r.getString(2)),args);}

    Proposal propose(String goal){
        access(true,false);
        var cfg=properties.getLangchain();
        if(!"v3".equals(cfg.getRuntimeProtocol()) || cfg.getServiceKey().length()<32 ||
                goal.matches("(?is).*(密码|口令|密钥|令牌|password|secret|token|api.?key|bearer\\s+).*"))
            throw invalid("请使用下方表单，密码只能在新账号确认时单独填写");
        if(goal.matches("(?s).*(仅这周|下周|某一周|只改一周|本周|第[0-9一二三四五六七八九十]+周).*"))
            throw invalid("此表单修改整学期周课表，无法只调整某一周");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);factory.setReadTimeout(30000);
        try {
            String result=clients.clone().requestFactory(factory).baseUrl(cfg.getBaseUrl()).build().post()
                    .uri("/internal/agent/v3/operations/plan").header("X-Agent-Service-Key",cfg.getServiceKey())
                    .body(new Goal(goal)).retrieve().body(String.class);
            if(result==null || result.length()>4096)throw new IllegalArgumentException();
            Proposal proposal=json.readerFor(Proposal.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).readValue(result);
            if(!proposal.action().keys.containsAll(proposal.fields().keySet()) ||
                    proposal.fields().values().stream().anyMatch(x->x.isBlank() || !goal.contains(x)))throw new IllegalArgumentException();
            var id=proposal.fields().get("id");
            if(id!=null && (!id.matches("[1-9][0-9]{0,18}") ||
                    !java.util.regex.Pattern.compile("(?<![0-9])"+id+"(?![0-9])").matcher(goal).find()))
                throw new IllegalArgumentException();
            return proposal;
        }catch(Exception ex){throw invalid("无法安全识别单项操作，请选择工具并填写表单");}
    }

    private String encode(Object value){
        try{return json.writeValueAsString(value);}catch(Exception ex){throw new IllegalStateException("无法保存预览");}
    }
    private <T> T decode(String text,Class<T> type){
        if(text==null)return null;
        try{return json.readValue(text,type);}catch(Exception ex){throw invalid("预览版本已失效，请重新生成");}
    }
    private record Saved(View view,String baseline,String payload) {}
    private Saved find(UUID id,long actor,boolean lock){
        var found=db.query("""
                SELECT *,IF(status IN ('PENDING','RUNNING','PAUSED') AND expires_at<=NOW(6),'EXPIRED',status) state
                FROM agent_operation WHERE actor_id=? AND id=?
                """+(lock?" FOR UPDATE":""),(r,n)->new Saved(new View(id,Action.valueOf(r.getString("action_name")),
                r.getString("semester_code"),r.getString("state"),r.getString("digest"),r.getString("expires_at"),
                decode(r.getString("preview"),JsonNode.class),decode(r.getString("receipt"),JsonNode.class)),
                r.getString("baseline"),r.getString("payload")),actor,id.toString());
        return found.stream().findFirst().orElseThrow(()->new BusinessException(4004,"预览不存在"));
    }
    View byRequest(UUID request) {
        long actor=access(false,false);
        var ids=db.queryForList("SELECT id FROM agent_operation WHERE actor_id=? AND request_id=?",String.class,actor,request.toString());
        return ids.isEmpty()?null:find(UUID.fromString(ids.get(0)),actor,false).view();
    }
    View get(UUID id){return find(id,access(false,false),false).view();}
    record Recent(UUID id,Action action,String status,String createdAt) {}
    List<Recent> recent(String code){
        return db.query("""
                SELECT id,action_name,IF(status IN ('PENDING','RUNNING','PAUSED') AND expires_at<=NOW(6),'EXPIRED',status),created_at
                FROM agent_operation WHERE actor_id=? AND semester_code=? ORDER BY created_at DESC LIMIT 30
                """,(r,n)->new Recent(UUID.fromString(r.getString(1)),Action.valueOf(r.getString(2)),r.getString(3),r.getString(4)),access(false,false),code);
    }
    private Semester lock(Form f){
        db.queryForList("SELECT id FROM semester_management_state WHERE id=1 FOR UPDATE");
        var s=SemesterAccess.readable(semesters.findByCodeForUpdate(f.semesterCode()).orElse(null));
        if(f.action().scoped()){
            if(f.action()!=Action.HISTORY_IMPORT)SemesterAccess.writable(s);
            if(db.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=? AND status IN ('pending','running')",Integer.class,s.getId())!=0)
                throw invalid("该学期正在排课");
        }
        return s;
    }
    private record Baseline(String hash,Map<String,String> parts){}
    private Baseline baseline(Semester s,Action a){
        Map<String,String> parts=new LinkedHashMap<>();
        var state=new ArrayList<Object>();
        state.add(db.queryForList("SELECT * FROM semester_management_state ORDER BY id"));
        state.add(db.queryForList("SELECT id,code,is_hidden,deleted_at,needs_schedule FROM semester ORDER BY id"));
        if(a==Action.IMPORT)parts.put("学期设置",hashes.hash(state));
        if(a.scoped()){
            state.add(inputs.fingerprint(s.getId()));
            state.add(db.queryForList("SELECT id,name,is_active FROM teacher ORDER BY id"));
            if(a==Action.IMPORT){
                parts.put("教师登记",hashes.hash(state.get(state.size()-1)));
                parts.put("排课规则",hashes.hash(rules.getCurrentRules()));
                parts.put("历史课表",hashes.hash(db.queryForList("SELECT * FROM historical_timetable_entry ORDER BY id")));
                parts.put("教师偏好",hashes.hash(db.queryForList("SELECT * FROM teacher_preference WHERE semester_id=? ORDER BY id",s.getId())));
                var exports=db.queryForList("SELECT * FROM export_record WHERE semester_id=? ORDER BY id",s.getId());
                parts.put("导出记录",hashes.hash(exports));
                state.add(exports);
                var placements=db.queryForList("SELECT * FROM manual_schedule_entry ORDER BY id");
                parts.put("已保存位置",hashes.hash(placements));
                state.add(placements);
                var catalog=db.queryForList("SELECT id,course_name,teacher_name FROM course ORDER BY id");
                parts.put("课程与任课教师",hashes.hash(catalog));
                state.add(catalog);
            }
        }
        return new Baseline(hashes.hash(state),parts);
    }
    private Change change(Form f,long actor,Semester semester){
        return switch(f.action()){
            case TEACHER_CREATE,TEACHER_UPDATE,TEACHER_DELETE -> directory.teachers(f);
            case USER_CREATE,USER_UPDATE,USER_DELETE,USER_ROLE -> directory.accounts(f,actor);
            case POSITION_SAVE,POSITION_DELETE,DRAFT_SAVE,DRAFT_DELETE,IMPORT_LOCK,PUBLIC_DELETE -> timetable.prepare(f,semester);
            case IMPORT -> throw invalid("请上传文件");
            default -> academic.prepare(f,semester);
        };
    }
    private Object previewOf(Change change){return decode(encode(Map.of("before",change.before(),"after",change.after())),JsonNode.class);}
    private record Payload(Form form,ImportWorkspace.Batch batch,Map<String,String> parts){}
    private record RequestContent(Form form,ImportWorkspace.Batch batch){}
    private static final List<String> COUNTS=List.of("replaceCourses","preservePublic","savedPositions","lessons","exports","plans","drafts");

    static Drift compare(Map<String,String> previous,Map<String,String> now,JsonNode preview,Map<String,Object> impact){
        var changes=new ArrayList<String>();
        if(previous!=null)now.forEach((key,value)->{
            if(!Objects.equals(previous.get(key),value))changes.add(key);
        });
        var counts=new ArrayList<CountChange>();
        for(String key:COUNTS){
            int old=preview.path(key).asInt();
            int current=((Number)impact.get(key)).intValue();
            if(old!=current)counts.add(new CountChange(key,old,current));
        }
        if(changes.isEmpty() && counts.isEmpty())changes.add("课程详情、约束或排课数据");
        return new Drift(true,changes,counts);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Drift verify(UUID id,ReviewControl control){
        var saved=find(id,access(false,true),true);
        var view=saved.view();
        if(view.action()!=Action.IMPORT || !Set.of("PENDING","PAUSED").contains(view.status()) ||
                !control.digest().equals(view.digest()))throw invalid("预览已变化或已过期，请重新打开");
        var payload=decode(saved.payload(),Payload.class);
        var semester=lock(payload.form());
        var latest=baseline(semester,Action.IMPORT);
        if(latest.hash().equals(saved.baseline()))return new Drift(false,List.of(),List.of());
        return compare(payload.parts(),latest.parts(),(JsonNode)view.preview(),imports.impact(semester.getId(),payload.batch()));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public View control(UUID id,ReviewControl control,boolean resume){
        long actor=access(false,true);
        var saved=find(id,actor,true);
        var view=saved.view();
        String from=resume?"PAUSED":"RUNNING",to=resume?"RUNNING":"PAUSED";
        String next=hashes.hash(List.of(id,actor,control.digest(),to));
        if(view.action()!=Action.IMPORT)throw invalid("只支持控制教学任务导入试排");
        if(to.equals(view.status()) && next.equals(view.digest()))return view;
        if(!from.equals(view.status()) || !view.digest().equals(control.digest()))
            throw invalid("试排状态已变化或已过期，请重新打开");
        if(resume){
            var payload=decode(saved.payload(),Payload.class);
            var semester=lock(payload.form());
            if(!baseline(semester,Action.IMPORT).hash().equals(saved.baseline()))
                throw invalid("数据已变化，请核对差异并重新上传预检");
            var snapshot=imports.freeze(semester,payload.batch());
            trials.reserve(id,next);
            afterCommit(()->trials.dispatch(id,actor,semester.getId(),next,snapshot,view.preview()));
        }else afterCommit(()->trials.stop(view.digest()));
        if(db.update("""
                UPDATE agent_operation SET status=?,digest=?,receipt=JSON_QUOTE(?),expires_at=DATE_ADD(NOW(6),INTERVAL 15 MINUTE)
                WHERE id=? AND actor_id=? AND status=? AND digest=? AND expires_at>NOW(6)
                """,to,next,resume?"已重新排队，等待求解":"已暂停并保留预检结果。恢复后将从头试排。",
                id.toString(),actor,from,view.digest())!=1)throw invalid("试排已失效，请重新打开");
        return find(id,actor,false).view();
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public View preview(Form form,ImportWorkspace.Batch file,MultipartFile workbook) {
        form.check();
        boolean importing=form.action()==Action.IMPORT;
        if(importing!=(file!=null) || form.action().supplementary()!=(workbook!=null))throw invalid("请使用对应的上传或表单入口");
        long actor=access(!importing,true);
        String hash=workbook==null?hashes.hash(new RequestContent(form,file)):hashes.hash(List.of(form,timetable.identify(workbook)));
        var existing=db.queryForList("SELECT id,request_hash FROM agent_operation WHERE actor_id=? AND request_id=?",actor,form.requestId().toString());
        if(!existing.isEmpty()){
            if(!hash.equals(existing.get(0).get("request_hash")))throw invalid("请求号已用于其他内容");
            return find(UUID.fromString(existing.get(0).get("id").toString()),actor,false).view();
        }
        actors.guard(actor,form.requestId(),form.action(),form.semesterCode());
        var semester=lock(form);
        var baseline=baseline(semester,form.action());
        var id=UUID.randomUUID();
        ImportWorkspace.Batch batch=null;
        Object review;
        ImportWorkspace.Frozen frozen=null;
        String state="PENDING";
        if(importing){
            batch=imports.inspect(file,rules.getCurrentRules());
            review=imports.impact(semester.getId(),batch);
            state=batch.rows().isEmpty()?"BLOCKED":batch.trialRows().isEmpty()?"PENDING":"RUNNING";
            if(!batch.trialRows().isEmpty()){
                frozen=imports.freeze(semester,batch);
            }
        }else review=previewOf(workbook==null?change(form,actor,semester):timetable.upload(form,semester,workbook));
        String digest=hashes.hash(List.of(id,actor,baseline.hash(),hash,review));
        if(frozen!=null){
            var snapshot=frozen;
            trials.reserve(id,digest);
            afterCommit(()->trials.dispatch(id,actor,semester.getId(),digest,snapshot,review));
        }
        db.update("""
                INSERT INTO agent_operation(id,actor_id,request_id,request_hash,semester_code,action_name,status,baseline,digest,payload,preview,expires_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,DATE_ADD(NOW(6),INTERVAL 15 MINUTE))
                """,id.toString(),actor,form.requestId().toString(),hash,form.semesterCode(),form.action().name(),state,baseline.hash(),digest,
                encode(new Payload(form,batch,baseline.parts())),encode(review));
        return find(id,actor,false).view();
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public View decide(UUID id,Decision decision,boolean confirm,MultipartFile workbook){
        long actor=access(confirm,true);
        var entry=find(id,actor,true);
        var view=entry.view();
        if(!view.digest().equals(decision.digest()))throw invalid("确认内容不匹配，请重新核对");
        if(view.status().equals(confirm?"APPLIED":"CANCELLED"))return view;
        if(!view.status().equals("PENDING") && (confirm || !Set.of("RUNNING","PAUSED").contains(view.status())))throw invalid("预览已失效或当前不可确认");
        Object receipt=null;
        if(confirm){
            var payload=decode(entry.payload(),Payload.class);
            actors.guard(actor,payload.form().requestId(),view.action(),view.semesterCode());
            var f=payload.form();
            var semester=lock(f);
            if(!baseline(semester,f.action()).hash().equals(entry.baseline()))throw invalid("数据已变化，请重新生成预览");
            if(f.action()==Action.IMPORT)receipt=imports.apply(semester.getId(),payload.batch());
            else {
                if(f.action().supplementary()!=(workbook!=null))throw invalid("请重新选择原始工作簿");
                var change=workbook==null?change(f,actor,semester):timetable.upload(f,semester,workbook);
                if(!previewOf(change).equals(view.preview()))throw invalid("变更对象已更新，请重新预览");
                receipt=change.apply().apply(decision.password());
            }
            entities.flush();
        }else if(view.action()==Action.IMPORT)afterCommit(()->trials.stop(view.digest()));
        if(db.update("UPDATE agent_operation SET status=?,payload=NULL,receipt=?,decided_at=NOW(6) WHERE id=? AND expires_at>NOW(6)",
                confirm?"APPLIED":"CANCELLED",encode(receipt),id.toString())!=1)throw invalid("确认超时，操作已回滚");
        return find(id,actor,false).view();
    }
    private void afterCommit(Runnable action){
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){action.run();}
        });
    }
}
