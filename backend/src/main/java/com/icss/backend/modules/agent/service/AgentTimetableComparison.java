package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import java.util.*;

/** Exact descriptive differences of existing snapshot analyses, never feasibility or policy. */
final class AgentTimetableComparison {
    private AgentTimetableComparison() { }
    static RuntimeToolResult compare(RuntimeToolResult left,RuntimeToolResult right,String version) {
        boolean ready=ready(left) && ready(right);
        Map<String,Object> facts=new LinkedHashMap<>();
        facts.put("left",side(left));facts.put("right",side(right));facts.put("comparison_available",ready);
        facts.put("score_comparison_available",false);
        facts.put("commute_evidence_available",false);facts.put("feasibility_checked",false);
        facts.put("limitations",List.of("比较所选已保存记录的描述性指标，不代表真实到校/往返、同门课复习周期或候选调整可行性",
                "数值较大或较小不自动等于更合理；不同范围分别标注，不把工作日与含周末空闲混用",
                "没有比较求解总分；草稿版本号不适用于已保存课表，保存来源使用内容摘要",
                "空结果仅表示所选系统记录无匹配，不能证明现实中没有课"));
        boolean sameFilters=List.of("class_name","teacher_name","course_name","course_id","day").stream()
                .allMatch(key->Objects.equals(left.scope().get(key),right.scope().get(key)));
        facts.put("same_filter_scope",sameFilters);
        if(ready) {
            JsonNode l=(JsonNode)left.facts().get("analysis"),r=(JsonNode)right.facts().get("analysis");
            var comparisons=new ArrayList<Map<String,Object>>();
            metric(comparisons,"class_blocks","班级课块数","块",l.path("itemCount"),r.path("itemCount"));
            metric(comparisons,"class_periods","累计班级课时数","节",periods(l),periods(r));
            metric(comparisons,"max_daily_class_periods","单日最大班级课时数","节",maximumDaily(l,false),maximumDaily(r,false));
            metric(comparisons,"max_daily_occupied_periods","单日最大占用节次并集","节",maximumDaily(l,true),maximumDaily(r,true));
            metric(comparisons,"teaching_days","上课天数","天",l.path("distribution").path("teachingDayCount"),r.path("distribution").path("teachingDayCount"));
            metric(comparisons,"longest_free_weekday_run","本周最长连续空闲工作日","天",l.path("distribution").path("longestFreeWeekdayRun"),r.path("distribution").path("longestFreeWeekdayRun"));
            metric(comparisons,"longest_free_week_run","本周含周末最长连续空闲日","天",l.path("distribution").path("longestFreeWeekRun"),r.path("distribution").path("longestFreeWeekRun"));
            metric(comparisons,"class_overlaps","所选班级记录重叠数","次",l.path("classOverlapCount"),r.path("classOverlapCount"));
            metric(comparisons,"teacher_overlaps","所选教师记录重叠数","次",l.path("teacherOverlapCount"),r.path("teacherOverlapCount"));
            facts.put("metric_comparisons",comparisons);
            facts.put("descriptive_metric_summary",comparisons.stream().map(row->
                    scopeLabel(left)+"："+row.get("label")+row.get("left")+row.get("unit")+"；"
                    +scopeLabel(right)+"："+row.get("label")+row.get("right")+row.get("unit")).toList());
        }
        for(String key:List.of("metric_definitions","daily_consecutive_definition","distribution_definition")) {
            Object definition=left.facts().containsKey(key)?left.facts().get(key):right.facts().get(key);
            if(definition!=null)facts.put(key,definition);
        }
        var refs=new LinkedHashSet<>(left.evidenceRefs());refs.addAll(right.evidenceRefs());
        var candidates=new ArrayList<Map<String,Object>>();
        for(var candidate:left.candidates())candidates.add(Map.of("side","left","candidate",candidate));
        for(var candidate:right.candidates())candidates.add(Map.of("side","right","candidate",candidate));
        String status=ready?(left.status().equals("empty") && right.status().equals("empty")?"empty":"ok")
                : List.of(left.status(),right.status()).contains("forbidden")?"forbidden"
                : List.of(left.status(),right.status()).contains("unavailable")?"unavailable"
                : List.of(left.status(),right.status()).contains("ambiguous")?"ambiguous":"unavailable";
        // Both original analysis references are returned. The pair is not a new
        // single timetable source and cannot be passed back as source_ref.
        return new RuntimeToolResult(status,null,List.copyOf(refs),Map.of("left",left.scope(),"right",right.scope()),
                version,facts,List.of(),candidates,false,null,null);
    }
    private static boolean ready(RuntimeToolResult value) {
        return Set.of("ok","empty").contains(value.status()) && value.sourceRef()!=null
                && value.facts().get("analysis") instanceof JsonNode node && node.isObject()
                && node.path("dailyLoads").isArray() && node.path("itemCount").isIntegralNumber()
                && value.facts().get("total_matching") instanceof Number count
                && node.path("itemCount").longValue()==count.longValue();
    }
    private static String scopeLabel(RuntimeToolResult value) {
        String label=Objects.toString(side(value).get("label"),"");
        int day=value.scope().get("day") instanceof Number number?number.intValue():0;
        var qualifiers=new ArrayList<String>();
        String semester=Objects.toString(value.scope().get("semester_code"),"");
        if(!semester.isBlank())qualifiers.add(semester);
        qualifiers.add(day>=1 && day<=7?List.of("周一","周二","周三","周四","周五","周六","周日").get(day-1):"整周");
        for(String key:List.of("class_name","teacher_name","course_name")) {
            String name=Objects.toString(value.scope().get(key),"");if(!name.isBlank())qualifiers.add(name);
        }
        if(value.scope().get("course_id")!=null)qualifiers.add("课程编号"+value.scope().get("course_id"));
        return label+"（"+String.join("，",qualifiers)+"）";
    }
    private static Map<String,Object> side(RuntimeToolResult value) {
        Map<String,Object> side=new LinkedHashMap<>();
        side.put("status",value.status());side.put("source_ref",value.sourceRef());side.put("source_version",value.sourceVersion());side.put("scope",value.scope());
        side.put("evidence_refs",value.evidenceRefs());
        boolean draft="draft".equals(value.scope().get("source")),saved="saved".equals(value.scope().get("source"));
        side.put("label",draft?"方案"+value.scope().get("draft_slot")+"《"+Objects.toString(value.scope().get("draft_name"),"未命名")+"》（v"+value.scope().get("draft_version")+"）":saved?"已保存课表":"未取得课表来源");
        side.put("version_kind",draft?"draft_revision":saved?"content_digest":"unavailable");
        if(ready(value)) {
            Map<String,Object> summary=new LinkedHashMap<>();
            for(String key:List.of("analysis","total_matching","rules","period_part_boundaries","clock_times_available"))
                if(value.facts().containsKey(key))summary.put(key,value.facts().get(key));
            side.put("facts",summary);
        }else side.put("facts",value.facts());
        return side;
    }
    private static JsonNode maximumDaily(JsonNode analysis,boolean occupied) {
        if(!analysis.path("dailyLoads").isArray())return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
        long maximum=0;
        for(var day:analysis.path("dailyLoads")) {
            var value=day.path(occupied?"occupiedPeriods":"classPeriodCount");
            if(occupied?!value.isArray():!value.isIntegralNumber())return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
            maximum=Math.max(maximum,occupied?value.size():value.longValue());
        }
        return com.fasterxml.jackson.databind.node.LongNode.valueOf(maximum);
    }
    private static JsonNode periods(JsonNode analysis) {
        if(!analysis.path("dailyLoads").isArray())return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
        long count=0;for(var day:analysis.path("dailyLoads")) {
            if(!day.path("classPeriodCount").isIntegralNumber())return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
            count+=day.path("classPeriodCount").longValue();
        }
        return com.fasterxml.jackson.databind.node.LongNode.valueOf(count);
    }
    private static void metric(List<Map<String,Object>> rows,String name,String label,String unit,JsonNode left,JsonNode right) {
        if(!left.isIntegralNumber() || !right.isIntegralNumber())return;
        long l=left.longValue(),r=right.longValue();
        rows.add(Map.of("metric",name,"label",label,"unit",unit,"left",l,"right",r,
                "right_minus_left",r-l,"relation",l==r?"equal":l>r?"left_higher":"right_higher"));
    }
}
