package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.service.DraftLessonMoveService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;
import java.util.stream.Collectors;

/** Internal composition only; no HTTP/model tool, pending action or business write. */
@Service
public class AgentDraftCandidateService {
    private final AgentRuntimeContexts contexts;
    private final AgentReadTools readers;
    private final DraftLessonMoveService drafts;
    private final ObjectMapper mapper;
    public AgentDraftCandidateService(AgentRuntimeContexts contexts,AgentReadTools readers,
            DraftLessonMoveService drafts,ObjectMapper mapper) {
        this.contexts=contexts;this.readers=readers;this.drafts=drafts;this.mapper=mapper;
    }
    public record Checked(String sourceRef,String sourceVersion,String semester,int slot,Long draftId,
                          long draftVersion,ScheduleRules rules,List<DraftLessonMoveService.ExplicitMove> moves,
                          String nativePlanJson) {
        public Checked { moves=List.copyOf(moves); }
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=8)
    public Checked check(AgentRuntimeContexts.Context context,String trustedWriteSemester,JsonNode input) {
        contexts.require(context.ref);
        context.countRead("check_change_candidates");
        return verify(context,trustedWriteSemester,input);
    }
    Checked verify(AgentRuntimeContexts.Context context,String trustedWriteSemester,JsonNode input) {
        var selection=AgentChangeSelection.parse(context,trustedWriteSemester,input);
        if(!"draft".equals(selection.scope().get("source")))
            throw new BusinessException(4001,"此候选校验仅支持草稿，不把已保存课表行编号当作Lesson编号");
        // Re-read exactly the original scope. Analysis does not mint unobserved row references.
        var query=mapper.createObjectNode();
        for(String key:List.of("semester_code","source","draft_slot","class_name","teacher_name","course_name","course_id","day"))
            if(selection.scope().containsKey(key))query.set(key,mapper.valueToTree(selection.scope().get(key)));
        query.put("source_ref",selection.sourceRef());
        var fresh=readers.verifySnapshot(context,query);
        if(!"ok".equals(fresh.status()) || !selection.sourceRef().equals(fresh.sourceRef())
                || !selection.sourceVersion().equals(fresh.sourceVersion()))
            throw new BusinessException(4091,"候选来源已变化，请重新读取课节");
        var explicit=new ArrayList<DraftLessonMoveService.ExplicitMove>();
        for(var move:selection.moves()) {
            var original=context.requireRow(selection.sourceRef(),move.rowRef());
            var group=context.observedCourseRows(selection.sourceRef(),original.courseId());
            Set<String> classes=group.stream().map(AgentRuntimeContexts.Context.ObservedRow::className).collect(Collectors.toSet());
            // Only classes actually read in this scope may be affected; native validation checks completeness.
            explicit.add(new DraftLessonMoveService.ExplicitMove(original.courseId(),
                    List.of("周一","周二","周三","周四","周五","周六","周日").indexOf(original.day())+1,
                    original.startPeriod(),original.periodCount(),classes,move.targetDay(),move.targetStart()));
        }
        var scope=mapper.valueToTree(fresh.scope());
        var rules=selection.moves().get(0).original().rules();
        int slot=scope.path("draft_slot").asInt();long id=scope.path("draft_id").asLong();long version=scope.path("draft_version").asLong();
        var plan=drafts.previewExplicit(trustedWriteSemester,slot,id,version,rules,explicit);
        contexts.require(context.ref);
        try {
            return new Checked(selection.sourceRef(),selection.sourceVersion(),trustedWriteSemester,slot,id,version,
                    rules,explicit,mapper.writeValueAsString(plan));
        } catch(com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new BusinessException(4402,"候选结果序列化失败");
        }
    }
}
