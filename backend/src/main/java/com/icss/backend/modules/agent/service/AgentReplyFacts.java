package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import java.util.*;

/** Short factual clauses compiled only from request-local native values, never model prose. */
public final class AgentReplyFacts {
    private AgentReplyFacts(){}
    public static List<String> identityNames(Map<String,Object> guard) {
        return guard.get("candidates") instanceof List<?> values?values.stream().filter(String.class::isInstance).map(String.class::cast).filter(s->!s.isBlank()).distinct().toList():List.of();
    }
    public static String identityQuestion(Map<String,Object> guard) {
        String label=switch(Objects.toString(guard.get("entity_type"))){case "class"->"班级";case "teacher"->"教师";default->"课程";};
        var names=identityNames(guard);
        return names.isEmpty()?"还没找到“"+plain(Objects.toString(guard.get("query")))+"”对应的"+label+"，请补充完整名称。"
                :"你说的“"+plain(Objects.toString(guard.get("query")))+"”，是"+String.join("或",names.stream().limit(3).map(n->"《"+plain(n)+"》").toList())+"吗？";
    }
    public static List<Map<String,Object>> guards(AgentRuntimeContexts.Context context) {
        var output=new ArrayList<Map<String,Object>>();
        for(var guard:context.identityGuards()) {
            String question=identityQuestion(guard);
            List<String> proofs=List.of();
            for(var observation:context.observations()) {
                var resolution=observation.result().path("facts").path("resolution");
                if(Objects.equals(guard.get("query"),resolution.path("query").asText()) && Objects.equals(guard.get("entity_type"),resolution.path("type").asText())
                        && Objects.equals(guard.get("semester_code"),observation.result().path("scope").path("semester_code").asText())) {
                    var refs=new ArrayList<String>();for(var ref:observation.result().path("evidence_refs"))if(context.hasEvidence(ref.asText()))refs.add(ref.asText());proofs=List.copyOf(refs);
                }
            }
            if(proofs.isEmpty())proofs=context.evidenceRefs().stream().filter(ref->"runtime_context".equals(context.evidenceItem(ref).get("kind"))).limit(1).toList();
            output.add(context.replyFact("identity_question",question,proofs,null,null,Objects.toString(guard.get("semester_code"))).modelValue());
        }
        return output;
    }
    public static List<Map<String,Object>> initial(AgentRuntimeContexts.Context context,Map<String,Object> trusted,ObjectMapper mapper) {
        var output=new ArrayList<>(guards(context));var data=mapper.valueToTree(trusted);var system=data.path("system_context");
        var proof=context.evidenceRefs().stream().filter(ref->"runtime_context".equals(context.evidenceItem(ref).get("kind"))).limit(1).toList();
        if(!proof.isEmpty()) {
            try {String date=java.time.OffsetDateTime.parse(system.path("server_time").asText()).toLocalDate().format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日"));output.add(context.replyFact("context","系统日期是"+date,proof,null,null,"").modelValue());}catch(java.time.DateTimeException ignored){}
            output.add(context.replyFact("context","页面学期为"+data.path("scope").path("page_semester").asText("未指定")+"，默认读取学期为"+data.path("scope").path("default_read_semester").asText("未指定")+"；学校校历与政策检索尚未接入，不能据此确认当前教学周。",proof,null,null,"").modelValue());
            if(!data.path("pending_preview").path("summary").asText().isBlank())output.add(context.replyFact("preview","目前有待确认调整："+data.path("pending_preview").path("summary").asText()+"；尚未执行。",proof,null,null,"").modelValue());
            if(!data.path("capabilities").path("can_prepare_optimization").asBoolean())output.add(context.replyFact("optimization_unavailable","当前服务尚未启用整表优化计算；可以完整读取并分析课表，但本轮没有开始整表优化，也没有修改课表。",proof,null,null,"").modelValue());
        }
        return output;
    }
    public static RuntimeToolResult publish(AgentRuntimeContexts.Context context,String tool,RuntimeToolResult nativeResult,ObjectMapper mapper) {
        var clauses=new ArrayList<Map<String,Object>>();var result=mapper.valueToTree(nativeResult);var facts=result.path("facts");
        String code=result.path("scope").path("semester_code").asText();var proof=nativeResult.evidenceRefs();String source=nativeResult.sourceRef();
        if(!context.identityGuards().isEmpty())clauses.addAll(guards(context));
        else if(Set.of("read_timetable","analyze_timetable").contains(tool) && Set.of("ok","empty").contains(nativeResult.status()) && source!=null && context.hasSource(source)) {
            JsonNode rows=facts.path("placements");if(!rows.isArray())rows=facts.path("course_overview");
            for(var row:rows) {
                String ref=row.path("row_ref").asText();if(!ref.isBlank() && !context.hasRow(ref))continue;
                String text=plain(row.path("class_name").asText())+"《"+plain(row.path("course_name").asText())+"》"+plain(row.path("task_type_label").asText("类型未登记"))
                        +"，现排在"+plain(row.path("time_label").asText())+"，连续"+row.path("period_count").asInt()+"节";
                clauses.add(context.replyFact("course_block",text,proof,source,ref.isBlank()?null:ref,code).modelValue());
                if(clauses.size()>=6)break;
            }
            var scope=result.path("scope");var analysis=facts.path("analysis");long total=facts.path("total_matching").asLong(-1),periods=0;
            boolean complete=total>=0 && analysis.path("itemCount").asLong(-2)==total && analysis.path("dailyLoads").isArray();
            for(var day:analysis.path("dailyLoads")){if(!day.path("classPeriodCount").isIntegralNumber())complete=false;periods+=day.path("classPeriodCount").asLong();}
            if(total>=0)clauses.add(context.replyFact("scope_total",AgentNativeFactRenderer.scope(scope)+"：共"+total+"个班级课块"+(complete?"，合计"+periods+"课时":""),proof,source,null,code).modelValue());
            if(complete) {
                var dailyTotals=new ArrayList<String>();
                for(var day:analysis.path("dailyLoads"))dailyTotals.add(day.path("dayName").asText()+day.path("classPeriodCount").asLong()+"课时");
                clauses.add(context.replyFact("daily_totals","所选完整范围的每天课时："+String.join("、",dailyTotals)+"。",proof,source,null,code).modelValue());
            }
            if(!scope.path("course_name").asText().isBlank() && !scope.path("class_name").asText().isBlank()) {
                var taskTypes=new HashSet<String>();for(var item:facts.path("course_overview"))taskTypes.add(item.path("task_type").asText());
                if(taskTypes.contains("theory") && taskTypes.contains("experimental_practical") && AgentConversationContext.nativeTaskType(context,result).isBlank())
                    clauses.add(context.replyFact("task_choice","这门课在该班同时有理论课和实验/实践课。你想调整理论课、实验课，还是两部分一起调整？",proof,source,null,code).modelValue());
            }
            if(complete) {
                var distribution=analysis.path("distribution");
                if(distribution.path("freeWeekdays").isArray())clauses.add(context.replyFact("distribution","该完整读取范围的上课日为"+days(distribution.path("teachingDays"))+"；无课工作日为"+days(distribution.path("freeWeekdays"))+"，最长连续空闲工作日为"+distribution.path("longestFreeWeekdayRun").asInt()+"天。这里不含教师其它班或系统外任务。",proof,source,null,code).modelValue());
                for(var day:analysis.path("dailyLoads"))if(day.path("classPeriodCount").isIntegralNumber() && day.path("occupiedPeriods").isArray())
                    clauses.add(context.replyFact("daily_load",day.path("dayName").asText()+"在所选范围合计"+day.path("classPeriodCount").asLong()+"课时，占用"+day.path("occupiedPeriods").size()+"个不同节次，最长连续占用"+day.path("longestConsecutivePeriodCount").asLong()+"节。课时累加与不同节次并集采用不同口径。",proof,source,null,code).modelValue());
                if(analysis.path("classOverlapCount").isIntegralNumber() && analysis.path("teacherOverlapCount").isIntegralNumber())clauses.add(context.replyFact("overlaps","所选记录内有"+analysis.path("classOverlapCount").asLong()+"处班级重合、"+analysis.path("teacherOverlapCount").asLong()+"处教师重合；不覆盖教师其它班或完整调整可行性。",proof,source,null,code).modelValue());
            }
        } else if(tool.equals("compare_timetables") && facts.path("comparison_available").asBoolean()) {
            String left=AgentNativeFactRenderer.scope(facts.path("left").path("scope")),right=AgentNativeFactRenderer.scope(facts.path("right").path("scope"));
            clauses.add(context.replyFact("comparison_scope","左侧为"+left+"；右侧为"+right,proof,null,null,code).modelValue());
            for(var metric:facts.path("metric_comparisons"))if(metric.path("left").isIntegralNumber() && metric.path("right").isIntegralNumber()) {
                long l=metric.path("left").asLong(),r=metric.path("right").asLong();
                String text=metric.path("label").asText()+"：左侧"+l+"，右侧"+r+"；"+(l==r?"两侧相同":l<r?"左侧更少":"右侧更少");
                clauses.add(context.replyFact("comparison_metric",text,proof,null,null,code).modelValue());
            }
        } else if(tool.equals("read_rules_and_exclusions") && nativeResult.status().equals("ok")) {
            var rules=facts.path("saved_rules");var parts=rules.path("periodCounts");
            clauses.add(context.replyFact("rules","保存规则：上午"+parts.path("morning").asInt()+"节、下午"+parts.path("afternoon").asInt()+"节、晚上"+parts.path("evening").asInt()+"节；班级重合"+(rules.path("allowCourseOverlap").asBoolean()?"允许":"不允许")+"，跨时段连课"+(rules.path("allowCrossPeriod").asBoolean()?"允许":"不允许")+"。这是系统保存规则，不是学校政策或完整求解约束。",proof,source,null,code).modelValue());
            clauses.add(context.replyFact("exclusions","当前任务共排除"+facts.path("total_excluded").asLong()+"门，其中自动"+facts.path("automatic_excluded_count").asLong()+"门、仅手动"+facts.path("manual_only_excluded_count").asLong()+"门；数量覆盖整个学期，不限于这页名单。",proof,source,null,code).modelValue());
        } else if(tool.equals("list_timetable_sources") && nativeResult.status().equals("ok")) {
            for(var item:facts.path("sources")) {
                String text=switch(item.path("source").asText()){case "draft"->"已保存方案"+item.path("draft_slot").asInt()+"《"+item.path("name").asText()+"》";case "latest_plan"->"最新已发布方案《"+item.path("plan_name").asText()+"》版本"+item.path("plan_version").asLong();default->"已保存课表";};
                clauses.add(context.replyFact("source_catalog",text+"；这里只确认来源目录，还未读取内容。",proof,null,null,code).modelValue());
            }
        } else if(AgentOptimizationTools.TOOLS.contains(tool) && nativeResult.status().equals("ok")) {
            String kind="optimization_status";
            if(tool.equals("read_optimization_scope"))kind=Set.of("choose_tasks","over_limit").contains(facts.path("insertion_next").asText())
                    ?"optimization_task_choice":"optimization_scope";
            clauses.add(context.replyFact(kind,plain(facts.path("message").asText()),proof,null,null,code).modelValue());
        } else if(tool.equals("read_task_progress") && Set.of("ok","empty").contains(nativeResult.status())) {
            String text=nativeResult.status().equals("empty")?"未找到你在该学期创建的排课任务。":"本次任务状态为“"+facts.path("status").asText()+"”"+(facts.path("placement_count").isIntegralNumber()?"，任务自身快照有"+facts.path("placement_count").asLong()+"条记录":"；没有可核对的任务排课数量快照")+"；运行进度仅是耗时估计，不代表实际完成率。";
            clauses.add(context.replyFact("task_progress",text,proof,source,null,code).modelValue());
        } else if(tool.equals("read_change_history") && Set.of("ok","empty").contains(nativeResult.status())) {
            clauses.add(context.replyFact("history_scope","本次读取"+facts.path("returned_count").asLong()+"条系统调课审计"+(facts.path("exhaustive").asBoolean()?"，已覆盖该学期当前可读记录":"，只是最近的有限记录")+"，不包含草稿调整。",proof,source,null,code).modelValue());
            int count=0;for(var item:facts.path("records")){if(++count>3)break;clauses.add(context.replyFact("history_record","历史记录“"+item.path("summary").asText()+"”，状态“"+item.path("status").asText()+"”；这是历史记录，不是本轮执行。",proof,source,null,code).modelValue());}
        } else if(tool.equals("resolve_entities") && nativeResult.status().equals("ok")) {
            var resolution=facts.path("resolution");String name=resolution.path("canonicalName").asText(resolution.path("canonical_name").asText());
            if(!name.isBlank())clauses.add(context.replyFact("identity_match","已找到登记名称“"+plain(name)+"”；这只确认名称匹配，还未读取课表。",proof,null,null,code).modelValue());
        } else if(tool.equals("find_available_slots") && Set.of("ok","empty").contains(nativeResult.status())) {
            String part=switch(facts.path("required_part").asText()){case "evening"->"晚间";case "morning"->"上午";case "afternoon"->"下午";case "daytime"->"白天";default->"";};
            int index=0;
            for(var option:facts.path("options")) {
                String text="备选"+(++index)+"："+plain(option.path("label").asText())+(facts.path("joint").asBoolean()?"（理论与实验联合校验，无需移动其他课程）":"（"+plain(option.path("part").asText())+"，连续"+option.path("period_count").asInt()+"节）");
                clauses.add(context.replyFact("available_slot",text,proof,source,null,code).modelValue());
            }
            clauses.add(context.replyFact("availability",index==0?"这次有限搜索没有找到符合"+part+"要求的备选，暂不能据此断定没有可用时段。"
                    :"这次找到"+index+"个符合"+part+"要求、通过该课移动校验的备选，选定后仍需生成预览并由你确认。",proof,source,null,code).modelValue());
            if(facts.path("affected_classes").size()>1){var names=new ArrayList<String>();for(var name:facts.path("affected_classes"))names.add(name.asText());clauses.add(context.replyFact("availability_impact","这是一节合班课；调整会同时影响"+String.join("、",names)+"。",proof,source,null,code).modelValue());}
        } else if(tool.equals("check_change_candidates") && nativeResult.status().equals("ok")) {
            clauses.add(context.replyFact("candidate",facts.path("summary").asText()+"；尚未执行，需要你确认预览。",proof,source,null,code).modelValue());
        } else if(Set.of("unavailable","stale","forbidden").contains(nativeResult.status())) {
            clauses.add(context.replyFact("limitation","这次查询未完成，不能据此判断没有课程或没有可用时段。",proof,null,null,code).modelValue());
        }
        var projected=new LinkedHashMap<>(nativeResult.facts());projected.put("reply_facts",List.copyOf(clauses));
        if(Set.of("read_timetable","analyze_timetable").contains(tool)) {
            String selected=AgentConversationContext.nativeTaskType(context,result);if(!selected.isBlank())projected.put("confirmed_task_type",selected);
        }
        return new RuntimeToolResult(nativeResult.status(),source,proof,nativeResult.scope(),nativeResult.sourceVersion(),projected,nativeResult.missingFields(),nativeResult.candidates(),nativeResult.truncated(),nativeResult.nextCursor(),nativeResult.error());
    }
    private static String plain(String value){return value.replace("{","（").replace("}","）").replace("\n"," ").replace("\r"," ");}
    private static String days(JsonNode values){var names=List.of("","周一","周二","周三","周四","周五","周六","周日");var result=new ArrayList<String>();for(var value:values)if(value.isIntegralNumber() && value.asInt()>0 && value.asInt()<names.size())result.add(names.get(value.asInt()));return result.isEmpty()?"无":String.join("、",result);}
}
