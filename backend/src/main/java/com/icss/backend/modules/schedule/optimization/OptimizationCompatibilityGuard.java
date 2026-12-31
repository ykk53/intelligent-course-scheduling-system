package com.icss.backend.modules.schedule.optimization;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.requirements.RequirementSet;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Also packaged into compatibility rollback. Presence of a new result is checked independently of job summaries. */
@Service
public class OptimizationCompatibilityGuard {
    private final JdbcTemplate jdbc;
    private final ObjectProvider<OptimizationInputService> inputs;
    private final ObjectProvider<OptimizationTimetable> timetables;
    private final boolean enabled;
    public OptimizationCompatibilityGuard(JdbcTemplate jdbc,ObjectProvider<OptimizationInputService> inputs,ObjectProvider<OptimizationTimetable> timetables,
            @Value("${schedule.optimization.enabled:false}") boolean enabled){this.jdbc=jdbc;this.inputs=inputs;this.timetables=timetables;this.enabled=enabled;}
    public boolean hasSource(Semester semester) {
        if(semester.getScheduleSourceTaskId()==null || !semester.getScheduleSourceTaskId().matches("[0-9]+"))return false;
        if(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='schedule_optimization_preparation'",Integer.class)==0)return false;
        return jdbc.queryForObject("SELECT COUNT(*) FROM schedule_optimization_preparation WHERE result_job_id=?",Integer.class,semester.getScheduleSourceTaskId())>0
                || jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE id=? AND JSON_UNQUOTE(JSON_EXTRACT(constraints_json,'$.resultKind'))='optimization-derived-solve' AND JSON_EXTRACT(constraints_json,'$.contractVersion')=1",Integer.class,semester.getScheduleSourceTaskId())>0;
    }
    public RequirementSet inherited(Semester semester){if(!hasSource(semester))return RequirementSet.EMPTY;requireEnabled();return inputs.getObject().inherit(semester.getScheduleSourceTaskId(),semester.getId());}
    public void validateSave(Semester semester,ScheduleSaveRequest save) {
        if(!hasSource(semester))return;requireEnabled();
        boolean derived=save.getSourceTaskId()!=null && !save.getSourceTaskId().equals(semester.getScheduleSourceTaskId());
        if(derived && jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE id=? AND semester_id=? AND status='completed' AND JSON_UNQUOTE(JSON_EXTRACT(constraints_json,'$.resultKind'))='optimization-derived-solve' AND JSON_UNQUOTE(JSON_EXTRACT(constraints_json,'$.sourceTaskId'))=?",Integer.class,save.getSourceTaskId(),semester.getId(),semester.getScheduleSourceTaskId())!=1)throw new BusinessException(4002,"优化来源已变化，请重新加载");
        var baseline=new ScheduleSaveRequest();org.springframework.beans.BeanUtils.copyProperties(save,baseline);baseline.setSourceTaskId(semester.getScheduleSourceTaskId());
        var request=new OptimizationContracts.Prepare("legacy-save",UUID.randomUUID().toString(),semester.getCode(),OptimizationContracts.Mode.BALANCE,
                firstClass(save),Set.of(),Set.of(),true,24,1000L,"",baseline);
        var s=inputs.getObject().capture(semester,request);var ps=ManualScheduleValidator.validate(save.getPlacements(),OptimizationTimetable.courses(s,semester.getId()),semester.getId(),s.rules());
        if(derived) {
            var facts=inputs.getObject().inherit(save.getSourceTaskId(),semester.getId());
            s=new OptimizationContracts.Snapshot(s.version(),s.request(),s.baselines(),s.rules(),s.currentRules(),s.catalog(),s.slots(),s.preferences(),s.inheritedRequirements(),facts,s.solveOptions(),s.history(),s.issues(),s.candidates(),s.receipt(),s.undoOfId(),s.undoOfRevision(),s.elapsedMillis(),s.searchConclusion());
        }
        var score=timetables.getObject().score(timetables.getObject().build(s,ps,Set.of(),Set.of(),false));
        if(score.initScore()!=0 || score.hardScore(0)!=0)throw new BusinessException(4002,"保存违反优化来源的有效要求或硬约束");
    }
    public void requireSupportedLessonWrite(Semester semester){if(hasSource(semester))throw new BusinessException(4105,enabled?"该课表含优化继承要求，请通过优化预览统一调整并确认":"兼容模式仅允许查看优化结果，拒绝保存、调课及再次求解");}
    private void requireEnabled(){if(!enabled)throw new BusinessException(4105,"兼容模式仅允许查看优化结果及审计，拒绝针对该来源写入");}
    private String firstClass(ScheduleSaveRequest save){if(save.getPlacements()==null || save.getPlacements().isEmpty())throw new BusinessException(4002,"请通过优化确认恢复空表，避免丢失来源要求");return save.getPlacements().get(0).getClassName();}
}
