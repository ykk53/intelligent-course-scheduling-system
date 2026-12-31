package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

/** Plain text and citations only. No URL fetching, model context injection or solver rule changes. */
@Service
public class PolicyLibrary {
    public record Edit(@NotNull UUID requestId,@NotNull UUID documentId,@Min(0) int revision,
                       @NotBlank @Size(max=20) String semesterCode,@NotBlank @Size(max=160) String title,
                       @NotBlank @Size(max=512) String source,@NotBlank @Size(max=16000) String body,boolean retired) {}
    public record Article(UUID documentId,int revision,String title,String source,String body,boolean retired) {}
    public record Ticket(UUID previewId,Article previous,Article proposed) {}
    public record Citation(UUID documentId,int revision,String title,String source,String excerpt) {}
    private final JdbcTemplate db;
    private final TaskRepository actors;
    private final SemesterRepository terms;
    private final RequirementContextService hashes;
    private final boolean enabled,write;
    public PolicyLibrary(JdbcTemplate db,TaskRepository actors,SemesterRepository terms,RequirementContextService hashes,
                         AgentProperties properties,@Value("${agent.tasks.library:false}") boolean library,
                         @Value("${agent.tasks.enabled:false}") boolean tasks,@Value("${agent.tasks.write:false}") boolean write,
                         @Value("${agent.tasks.trial:false}") boolean trial,
                         @Value("${schedule.optimization.enabled:false}") boolean optimization) {
        this.db=db;this.actors=actors;this.terms=terms;this.hashes=hashes;
        this.enabled=properties.isEnabled() && tasks && library;this.write=write && trial && optimization;
    }
    private void check(){if(!enabled)throw invalid("本环境未启用制度库");}
    private long editor(){
        check();
        var user=AuthContext.get();
        if(!write || user==null || !user.getRoles().contains("ADMIN") || !actors.admin(user.getUserId(),true))
            throw new BusinessException(4030,"仅开放给已授权管理员");
        return user.getUserId();
    }
    private static final String SELECT="""
        SELECT p.document_id,p.revision,p.title,p.source_ref,p.body,p.retired FROM agent_policy_version p
        WHERE p.semester_id=?
        """;
    private static final String CURRENT="""
        AND p.retired=0 AND NOT EXISTS (SELECT 1 FROM agent_policy_version n
        WHERE n.document_id=p.document_id AND n.revision>p.revision)
        """;
    private List<Article> query(String sql,Object... args){
        return db.query(SELECT+sql,(r,n)->new Article(UUID.fromString(r.getString(1)),r.getInt(2),
                r.getString(3),r.getString(4),r.getString(5),r.getBoolean(6)),args);
    }
    public List<Article> search(String code,String keyword,int offset) {
        check();
        return search(SemesterAccess.readable(terms.findByCode(code).orElse(null)).getId(),keyword,offset);
    }
    private List<Article> search(long term,String keyword,int offset) {
        check();
        String q=keyword.strip();
        if(q.length()>100 || offset<0 || offset>100000)throw invalid("请检查检索范围");
        return query(CURRENT+"""
            AND (LOCATE(?,p.title)>0 OR LOCATE(?,p.body)>0 OR LOCATE(?,p.source_ref)>0)
            ORDER BY (LOCATE(?,p.title)>0) DESC,p.created_at DESC,p.document_id LIMIT 20 OFFSET ?
            """,term,q,q,q,q,offset);
    }
    static String excerpt(String text,String keyword) {
        int start=Math.max(0,text.indexOf(keyword)-48);
        int end=Math.min(text.length(),start+240);
        return (start>0?"…":"")+text.substring(start,end)+(end<text.length()?"…":"");
    }
    List<Citation> citations(long term,String keyword) {
        return search(term,keyword,0).stream().limit(5).map(a->new Citation(a.documentId(),a.revision(),
                a.title(),a.source(),excerpt(a.body(),keyword))).toList();
    }
    @Transactional
    public List<Article> history(String code,UUID id){
        editor();
        long term=SemesterAccess.readable(terms.findByCode(code).orElse(null)).getId();
        return query(" AND p.document_id=? ORDER BY p.revision DESC LIMIT 50",term,id.toString());
    }
    @Transactional
    public Ticket preview(Edit e) {
        long actor=editor();
        var term=SemesterAccess.readable(terms.findByCode(e.semesterCode()).orElse(null));
        var ticket=checkVersion(e,term.getId());
        db.update("DELETE FROM agent_policy_preview WHERE expires_at<NOW(6) LIMIT 100");
        db.update("INSERT INTO agent_policy_preview VALUES(?,?,?,DATE_ADD(NOW(6),INTERVAL 15 MINUTE))",
                ticket.previewId().toString(),actor,hashes.hash(e));
        return ticket;
    }
    private Ticket checkVersion(Edit e,long sid) {
        TaskPlanner.safeGoal(e.title()+" "+e.source()+" "+e.body());
        var old=query(" AND p.document_id=? ORDER BY p.revision DESC LIMIT 1",sid,e.documentId().toString());
        Article previous=old.isEmpty()?null:old.get(0);
        if(previous==null && (e.revision()!=0 || e.retired()) || previous!=null && previous.revision()!=e.revision())
            throw invalid("制度版本已变化，请重新检索");
        if(e.retired() && (previous.retired() || !e.title().equals(previous.title()) ||
                !e.source().equals(previous.source()) || !e.body().equals(previous.body())))throw invalid("停用时不能同时修改条款");
        return new Ticket(UUID.randomUUID(),previous,new Article(e.documentId(),e.revision()+1,e.title(),e.source(),e.body(),e.retired()));
    }
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Article confirm(UUID previewId,Edit e) {
        long actor=editor();
        var term=SemesterAccess.readable(terms.findByCodeForUpdate(e.semesterCode()).orElse(null));
        String hash=hashes.hash(e);
        var done=db.queryForList("SELECT content_hash FROM agent_policy_version WHERE actor_id=? AND request_id=?",
                String.class,actor,e.requestId().toString());
        if(!done.isEmpty()){
            if(!done.get(0).equals(hash))throw invalid("请求编号已用于其他变更");
            return query(" AND p.actor_id=? AND p.request_id=?",term.getId(),actor,e.requestId().toString()).get(0);
        }
        if(db.update("DELETE FROM agent_policy_preview WHERE preview_id=? AND actor_id=? AND content_hash=? AND expires_at>NOW(6)",
                previewId.toString(),actor,hash)!=1)throw invalid("预览失效或内容已更改");
        var article=checkVersion(e,term.getId()).proposed();
        db.update("""
            INSERT INTO agent_policy_version(document_id,revision,semester_id,title,source_ref,body,retired,actor_id,request_id,content_hash)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,e.documentId().toString(),article.revision(),term.getId(),e.title(),e.source(),e.body(),e.retired(),actor,e.requestId().toString(),hash);
        return article;
    }
}
