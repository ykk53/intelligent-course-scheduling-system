package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import java.util.*;

/** User facts come exclusively from frozen native results. Model prose is never rendered. */
public final class AgentNativeFactRenderer {
    private final ObjectMapper mapper;
    private static final List<String> DAYS=List.of("整周","周一","周二","周三","周四","周五","周六","周日");
    public AgentNativeFactRenderer(ObjectMapper mapper){this.mapper=mapper;}

    public String render(AgentRuntimeContexts.Context context,Map<String,Object> trusted,JsonNode advice,
                         String status,Map<String,Object> pending) {
        return render(context,trusted,advice,status,pending,mapper.createArrayNode());
    }
    public String render(AgentRuntimeContexts.Context context,Map<String,Object> trusted,JsonNode advice,
                         String status,Map<String,Object> pending,JsonNode sections) {
        return render(context,trusted,advice,status,pending,sections,Set.of());
    }
    public String render(AgentRuntimeContexts.Context context,Map<String,Object> trusted,JsonNode advice,
                         String status,Map<String,Object> pending,JsonNode sections,Set<String> focusedRows) {
        var presentation=context.presentationConstraints();boolean listFreeOnly=Boolean.TRUE.equals(presentation.get("list_free_workdays_only"));
        boolean workdaysOnly=listFreeOnly;if(sections.isArray())for(var section:sections)if(section.asText().equals("workdays_only"))workdaysOnly=true;
        var report=new Report(5000);var metrics=new HashSet<String>();var rows=new HashSet<String>();
        if(pending!=null && pending.get("actionId") instanceof String)
            report.add("**待确认调整（尚未执行）**\n"+block(Objects.toString(pending.get("summary"),"")));
        var trustedNode=mapper.valueToTree(trusted);
        for(var guard:context.identityGuards()) {
            String type=Objects.toString(guard.get("entity_type"),"");String label=switch(type){case "class"->"班级";case "teacher"->"教师";default->"课程";};
            report.add("**需要确认查询对象**\n"+field(Objects.toString(guard.get("semester_code")))+"的"+label+"解析查询「"+field(Objects.toString(guard.get("query")))+"」未唯一匹配；没有用候选或全表替代它。");
            if(guard.get("candidates") instanceof List<?> names && !names.isEmpty()) {
                report.add("候选："+String.join("、",names.stream().map(name->field(Objects.toString(name))).toList())+"。请补充完整登记名，例如“"+label+"是……”，系统核实后继续原任务。");
            } else report.add("未找到匹配对象；请补充完整登记名，例如“"+label+"叫做……”，系统核实后继续原任务。");
            report.add("如果涉及多个学期，请注明学期编号；也可使用“确认"+label+"："+field(Objects.toString(guard.get("semester_code")))+"：完整登记名”。");
        }
        if(!context.identityGuards().isEmpty())report.add("也可说“取消查询”或点击“新建会话”，结束这次查询后再开始。");
        boolean hasTimetable=context.observations().stream().anyMatch(item->context.semesters.stream().anyMatch(code->hasObtainedScope(context,item.result(),code)));
        if(sections.isArray())for(var section:sections)switch(section.asText()) {
            case "context" -> renderContextBoundary(report,trustedNode);
            case "previous_scopes" -> {
                var previous=trustedNode.path("previous_sources");
                if(previous.isEmpty())report.add("未保留可核对的上一轮读取范围，不能补称已经覆盖所有班级。");
                else {report.add("上一轮保存的读取范围（仅范围描述，不恢复旧数据证据）：");
                    for(var source:previous) {
                        var prior=source.path("scope");boolean intersection=!prior.path("class_name").asText().isBlank() && !prior.path("teacher_name").asText().isBlank();
                        report.add(scope(prior)+(intersection?"。该次班级与教师同时筛选，只覆盖交集，不代表教师所有班级。":"。仅代表该次所列范围。"));
                    }}
            }
            case "conversation_assumptions" -> report.add("讨论中的假设或偏好不会自动写入系统排课规则或修改课表；它们不等于已登记约束。本轮聊天只能读取和准备待确认预览，执行仍需单独确认。");
            case "count_definitions" -> report.add("匹配条数是所选范围的记录数，本页条数只是已返回的分页明细；课块数不是课时数。分析覆盖完整匹配快照，不作为某一页；页数必须结合实际每页条数，不能从课时推断。节次编号相差1即相邻，但不表示属于同一课块或现实没有休息。");
            case "capabilities" -> renderCapabilities(report,trustedNode,hasTimetable);
            default -> { }
        }
        var observations=new ArrayList<>(context.observations());
        CourseFocus onlyCourse=focusedCourse(context,observations,focusedRows);
        observations.sort(Comparator.comparingInt(item->priority(item.tool())));
        for(var observation:observations) {
            var value=observation.result();var facts=value.path("facts");String outcome=value.path("status").asText();
            if(value.path("error").path("code").asText().equals("draft_not_found")) {
                report.add(field(observation.arguments().path("semester_code").asText())+"的方案位置"+number(observation.arguments(),"draft_slot")+"尚未保存或不存在，未取得该方案课表内容；这不表示有一份0课课表。");continue;
            }
            if(facts.path("reason").asText().equals("requested_source_mismatch")) {
                String code=observation.arguments().path("semester_code").asText();
                if(observations.stream().anyMatch(item->hasObtainedScope(context,item.result(),code)
                        || code.equals(item.arguments().path("semester_code").asText()) && item.result().path("error").path("code").asText().equals("draft_not_found")
                        && item.arguments().path("source").asText().equals("draft") && context.sourceAllowed(code,"draft",item.arguments().path("draft_slot").asInt())))continue;
                report.add("本轮查询来源与原文提到的服务器方案名称不一致，已停止读取；请明确要查看的保存课表或方案位置。");continue;
            }
            if(facts.path("reason").asText().equals("course_not_found")) {
                report.add("指定课程名称或编号没有取得本学期唯一有效匹配；未读取替代课表，不能据此说该班没有课。");continue;
            }
            if(!Set.of("ok","empty","ambiguous").contains(outcome) && !observation.tool().equals("compare_timetables")) {
                report.add("读取记录："+scope(value.path("scope").isEmpty()?observation.arguments():value.path("scope"))+"未完成；不能据此断言无课或没有可用安排。");
                continue;
            }
            if(facts.has("resolution") && !observation.tool().equals("resolve_entities")){renderResolution(report,facts.path("resolution"));continue;}
            switch(observation.tool()) {
                case "compare_timetables" -> {
                    if(!facts.path("comparison_available").asBoolean(false)) {
                        boolean obtainedSide=false;
                        for(String side:List.of("left","right")) {
                            var obtained=facts.path(side);String ref=obtained.path("source_ref").asText();
                            if(context.hasSource(ref) && obtained.path("facts").path("analysis").isObject()) {
                                obtainedSide=true;if(!metrics.add(ref))continue;report.add("以下仅为实际取得的一侧记录，不代表比较已经完成。");renderMetrics(report,obtained.path("scope"),obtained.path("facts"),workdaysOnly,listFreeOnly);
                            }
                        }
                        if(!obtainedSide)report.add("比较所需的完整来源尚未全部取得，不能生成完整比较或选出胜方。");
                        break;
                    }
                    report.add("**本轮快照比较**");
                    if(!workdaysOnly)for(var line:facts.path("descriptive_metric_summary"))report.add(field(line.asText()));
                    else for(var metric:facts.path("metric_comparisons"))if(metric.path("metric").asText().equals("longest_free_weekday_run"))
                        report.add(scope(facts.path("left").path("scope"))+"：最长连续空闲工作日"+number(metric,"left")+"天；"+scope(facts.path("right").path("scope"))+"："+number(metric,"right")+"天。");
                    for(String side:List.of("left","right")) {
                        var source=facts.path(side);String ref=source.path("source_ref").asText();
                        if(metrics.add(ref))renderMetrics(report,source.path("scope"),source.path("facts"),workdaysOnly,listFreeOnly);
                    }
                    report.add("上述是所选记录的描述性比较，不表示实际往返、学习效果或候选调整已经可行。");
                }
                case "analyze_timetable" -> {
                    if(onlyCourse!=null)break; // A requested course subtotal is rendered from complete native rows below.
                    if(metrics.add(value.path("source_ref").asText()))renderMetrics(report,value.path("scope"),facts,workdaysOnly,listFreeOnly);
                }
                case "read_timetable" -> {
                    if(listFreeOnly && facts.path("analysis").isObject() && context.hasSource(value.path("source_ref").asText())) {
                        if(metrics.add(value.path("source_ref").asText()))renderMetrics(report,value.path("scope"),facts,true,true);
                        break;
                    }
                    if(listFreeOnly && hasTimetable && observations.stream().anyMatch(item->item.result().path("facts").path("analysis").isObject()
                            || item.result().path("facts").path("comparison_available").asBoolean()))break;
                    if(!value.path("source_ref").isTextual() || !context.hasSource(value.path("source_ref").asText())
                            || !facts.path("placements").isArray() || !facts.path("total_matching").isIntegralNumber()) {
                        report.add("未取得指定范围的有效课表明细，可能需要确认对象或该方案尚未保存；不能据此断言没有课。");break;
                    }
                    String key=value.path("source_ref").asText()+":"+facts.path("cursor").asText();
                    if(rows.add(key)) {
                        boolean refined=observations.stream().anyMatch(later->later.tool().equals("read_timetable")
                                && moreSpecific(value,later.result()));
                        Set<String> displayRows=focusedRows;
                        if(onlyCourse!=null) {
                            var allCourseRows=new HashSet<String>();
                            for(var row:facts.path("placements"))if(onlyCourse.matches(row))allCourseRows.add(row.path("row_ref").asText());
                            if(allCourseRows.isEmpty())break;
                            displayRows=allCourseRows;
                            boolean complete=!value.path("truncated").asBoolean() && facts.path("cursor").asInt(-1)==0
                                    && facts.path("total_matching").asLong(-1)==facts.path("placements").size();
                            long periods=0;boolean valid=complete && !allCourseRows.isEmpty();
                            for(var row:facts.path("placements"))if(onlyCourse.matches(row)) {
                                if(!context.hasRow(row.path("row_ref").asText()) || !row.path("period_count").isIntegralNumber() || row.path("period_count").asLong()<1)valid=false;
                                else periods+=row.path("period_count").asLong();
                            }
                            if(valid)report.add("**"+scope(value.path("scope"))+"；仅班级「"+field(String.join("、",onlyCourse.classes()))+"」课程「"+field(onlyCourse.name())+"」**\n"
                                    +(value.path("scope").path("day").asInt(-1)==0?"该课程周课时合计":"该课程所选日期课时合计")+periods+"课时（按班级条目计数，来自本次完整匹配快照；不含其它课程）。");
                            else report.add("单门课程的完整记录尚未取得；下面仅列实际读到的明细，不用分页条目补称周课时合计。");
                        }
                        renderRows(report,value.path("scope"),value,facts,refined,observation.arguments().path("limit").asInt(100),displayRows);
                    }
                }
                case "resolve_entities" -> renderResolution(report,facts.path("resolution"));
                case "list_timetable_sources" -> renderCatalog(report,value.path("scope"),facts);
                case "read_rules_and_exclusions" -> renderRules(report,value.path("scope"),value,facts);
                case "find_available_slots" -> {
                    report.add("**原生有限备选："+scope(value.path("scope"))+"**");
                    if(facts.path("options").isEmpty())report.add("有限搜索未返回备选，不代表全局无可调整空间。");
                    for(var option:facts.path("options"))report.add(field(option.path("label").asText())+(facts.path("joint").asBoolean()?"；理论与实验联合校验，其他课无需移动":"；连续"+number(option,"period_count")+"节"));
                    report.add("这些只是该移动的有限备选；偏好仅影响排序，生成预览前仍需重新校验。");
                }
                case "read_task_progress" -> renderProgress(report,value.path("scope"),facts);
                case "read_change_history" -> renderHistory(report,value.path("scope"),facts);
                case "check_change_candidates" -> report.add("**原生候选校验**\n"+block(facts.path("summary").asText())+"\n校验不等于执行；实际待确认状态以本条最终卡片为准。");
                default -> { }
            }
        }
        if(report.text.isEmpty() && observations.isEmpty() && context.identityGuards().isEmpty())
            report.add("还没有取得支持本轮业务问题的证据。请补充要查询的对象或具体需求，我会据实查询。");
        if(status.equals("failed"))report.add("本轮未形成完整处理结果；上面仅列出实际取得的系统记录，没有凭此执行课表修改。");
        String factsBody=report.finish();String suggestions=Boolean.FALSE.equals(presentation.get("advice_allowed"))?"":renderAdvice(context,advice,pending,workdaysOnly);
        if(pending==null && context.identityGuards().isEmpty() && !focusedRows.isEmpty() && sections.isArray())for(var section:sections)
            if(section.asText().equals("change_target")){factsBody="请指定目标星期和开始节次，或让我先查符合你要求的可用时段。选定后会生成待确认预览。\n\n"+factsBody;break;}
        var bounded=new ArrayList<String>();int remaining=5900-factsBody.length()-40;
        for(String item:suggestions.split("\n\n"))if(!item.isBlank() && item.length()+2<=remaining){bounded.add(item);remaining-=item.length()+2;}
        return factsBody+(bounded.isEmpty()?"":"\n\n**建议与假设（尚未验证）**\n\n"+String.join("\n\n",bounded));
    }


    private record CourseFocus(String name,long id,Set<String> classes) {
        boolean matches(JsonNode row){return row.path("course_id").isIntegralNumber() && row.path("course_id").asLong()==id && name.equals(row.path("course_name").asText()) && classes.contains(row.path("class_name").asText());}
    }
    private CourseFocus focusedCourse(AgentRuntimeContexts.Context context,List<AgentRuntimeContexts.Context.ToolObservation> observations,Set<String> refs) {
        String name=null;Set<Long> ids=new HashSet<>();Set<String> classes=new HashSet<>();
        for(var item:observations)if(item.tool().equals("read_timetable") && context.hasSource(item.result().path("source_ref").asText()))
            for(var row:item.result().path("facts").path("placements"))if(refs.contains(row.path("row_ref").asText())) {
                String current=row.path("course_name").asText();
                if(!context.requestsOnlyCourse(current) || name!=null && !name.equals(current) || !row.path("course_id").isIntegralNumber())return null;
                name=current;ids.add(row.path("course_id").asLong());classes.add(row.path("class_name").asText());
            }
        return ids.size()==1?new CourseFocus(name,ids.iterator().next(),classes):null;
    }

    private void renderMetrics(Report out,JsonNode scope,JsonNode facts,boolean workdaysOnly,boolean listFreeOnly) {
        var analysis=facts.path("analysis");
        if(!analysis.isObject()){out.add("未取得可展示的完整统计快照。");return;}
        out.add("**"+scope(scope)+"**");
        if(listFreeOnly) {
            var distribution=analysis.path("distribution");
            if(distribution.isObject() && facts.path("total_matching").isIntegralNumber() && facts.path("total_matching").longValue()==analysis.path("itemCount").asLong(-1))
                out.add("所选记录中的连续空闲工作日区间："+runs(distribution.path("freeWeekdayRuns"))+"；最长"+number(distribution,"longestFreeWeekdayRun")+"天。仅反映上述读取范围。");
            else out.add("未取得所选整周完整记录的工作日空闲统计，不能用局部行补算。");
            return;
        }
        if(workdaysOnly)out.add("原始范围匹配"+number(facts,"total_matching")+"条（不是工作日计数）；以下仅展示其中工作日部分。");
        else out.add("本次匹配"+number(facts,"total_matching")+"条，统计纳入"+number(analysis,"itemCount")+"个班级课块条目；上课节次数按下面的同一范围计算。");
        boolean complete=!facts.path("total_matching").isIntegralNumber() || facts.path("total_matching").longValue()==analysis.path("itemCount").asLong(-1);
        if(!complete)out.add("原始匹配记录与纳入统计的数量不同；以下只描述纳入统计的记录，不据此断言完整空闲分布。");
        out.add("所选记录中周五在下午时段开始的课块"+number(analysis,"fridayAfternoonCount")+"个；这是起始课块数，不等于下午覆盖课块数或课时数。");
        var daily=analysis.path("dailyLoads");long total=0;boolean totalKnown=daily.isArray();
        for(var day:daily) {
            if(workdaysOnly && day.path("day").asInt()>5)continue;
            if(!day.path("classPeriodCount").isIntegralNumber())totalKnown=false;else total+=day.path("classPeriodCount").longValue();
            out.add(field(day.path("dayName").asText())+"："+number(day,"classBlockCount")+"个课块，"+number(day,"classPeriodCount")+"课时；占用节次"+integers(day.path("occupiedPeriods"))+"；整日最长连续占用"+number(day,"longestConsecutivePeriodCount")+"节。");
            for(var part:day.path("partLoads"))out.add("  "+field(part.path("partName").asText())+"：覆盖"+number(part,"classBlockCount")+"个班级课块，"+number(part,"classPeriodCount")+"课时，占用节次"+integers(part.path("occupiedPeriods"))+"；该时段最长连续占用"+number(part,"longestConsecutivePeriodCount")+"节。");
        }
        if(totalKnown)out.add((workdaysOnly?"上述工作日记录累计":"纳入统计的上述日期记录累计")+total+"课时（按班级条目计数，不是实际钟点时长）。");
        var distribution=analysis.path("distribution");
        if(distribution.isObject() && complete) {
            if(workdaysOnly) {
                var teaching=mapper.createArrayNode();for(var day:distribution.path("teachingDays"))if(day.asInt()>=1 && day.asInt()<=5)teaching.add(day);
                out.add("所选记录中的上课工作日："+days(teaching)+"；共"+teaching.size()+"天。");
            }else out.add("整周上课日："+days(distribution.path("teachingDays"))+"；共"+number(distribution,"teachingDayCount")+"天。");
            out.add("连续空闲工作日区间："+runs(distribution.path("freeWeekdayRuns"))+"；最长"+number(distribution,"longestFreeWeekdayRun")+"天。");
            if(!workdaysOnly)out.add("含周末连续空闲区间："+runs(distribution.path("freeWeekRuns"))+"；最长"+number(distribution,"longestFreeWeekRun")+"天。");
        }
        if(!workdaysOnly)for(var load:analysis.path("topClasses"))out.add("班级负载（原生最多前5项）："+field(load.path("className").asText())+"；累计班级课时"+number(load,"weeklyPeriods")+"；单日最大占用节次并集"+number(load,"maxDailyPeriods")+"；同一规则时段首尾之间的空节共"+number(load,"gapCount")+"节（不含整天空闲或午休）。");
        if(!workdaysOnly)for(var load:analysis.path("topTeachers"))out.add("教师负载（原生最多前5项）："+field(load.path("teacherName").asText())+"；按教师/课程/日/起始/长度去重后"+number(load,"weeklyPeriods")+"课时，上课"+number(load,"daysWithClasses")+"天，单日最大"+number(load,"maxDailyPeriods")+"课时；只覆盖所选记录，同课合班不重复计数。");
        if(!workdaysOnly)out.add("所选记录中的班级重叠"+number(analysis,"classOverlapCount")+"次、教师重叠"+number(analysis,"teacherOverlapCount")+"次；这些描述性指标不代替完整约束校验。");
        out.add("时段覆盖课块数可因跨段重复计入，不能相加当全天课块数；逐节拆分的课时可以相加。节次连续不证明现实没有休息。");
    }
    private boolean hasObtainedScope(AgentRuntimeContexts.Context context,JsonNode result,String code) {
        if(result.path("facts").path("comparison_available").isBoolean())
            return hasObtainedScope(context,result.path("facts").path("left"),code) || hasObtainedScope(context,result.path("facts").path("right"),code);
        return context.hasSource(result.path("source_ref").asText()) && code.equals(result.path("scope").path("semester_code").asText())
                && (result.path("facts").path("analysis").isObject() || result.path("facts").path("placements").isArray());
    }
    private boolean moreSpecific(JsonNode earlier,JsonNode later) {
        if(!later.path("facts").path("placements").isArray() || !earlier.path("source_version").equals(later.path("source_version")))return false;
        var first=earlier.path("scope");var second=later.path("scope");
        for(String key:List.of("semester_code","source","draft_slot","class_name","teacher_name","day"))if(!first.path(key).equals(second.path(key)))return false;
        return !earlier.equals(later) && (!second.path("course_name").asText().isBlank() || second.path("course_id").isIntegralNumber())
                && first.path("course_name").asText().isBlank() && !first.path("course_id").isIntegralNumber();
    }
    private void renderRows(Report out,JsonNode scope,JsonNode value,JsonNode facts,boolean refined,int pageSize,Set<String> focusedRows) {
        out.add("**"+scope(scope)+"**");
        out.add("匹配"+number(facts,"total_matching")+"条；本页实际返回"+facts.path("placements").size()+"条"+(value.path("truncated").asBoolean()?"，仍有后续页。":"。"));
        pageSize=Math.max(1,pageSize);long count=facts.path("total_matching").longValue();
        out.add("按每页"+pageSize+"条计算，容纳这些匹配记录需要"+((count+pageSize-1)/pageSize)+"页；这不是课时数。");
        if(!focusedRows.isEmpty())out.add("下方只展示本轮实际读取且选定的课程明细，不把原始匹配总数当作该课程的统计。");
        if(refined && focusedRows.isEmpty()){out.add("这次较宽读取用于定位课程；课程明细在后续精确范围中展示，不重复展开其它课程。");return;}
        boolean wholeFocus=focusedRows.isEmpty() || !value.path("truncated").asBoolean() && facts.path("cursor").asInt(-1)==0
                && facts.path("placements").size()==facts.path("total_matching").asLong(-1)
                && java.util.stream.StreamSupport.stream(facts.path("placements").spliterator(),false).allMatch(row->focusedRows.contains(row.path("row_ref").asText()));
        if(wholeFocus)renderReadSummary(out,facts);
        int shown=0;
        for(var row:facts.path("placements")) {
            if(!focusedRows.isEmpty() && !focusedRows.contains(row.path("row_ref").asText()))continue;
            if(shown++>=12){out.add("本条仅展开前12条明细，可继续缩小范围查询；不按这些展示行推断全表指标。");break;}
            out.add("- "+field(row.path("course_name").asText("名称未提供"))+"；班级"+field(row.path("class_name").asText())+"；教师"+field(row.path("teacher_name").asText("未提供"))+"；"+field(row.path("task_type_label").asText("类型未登记"))+"；"+field(row.path("time_label").asText("时间标签未提供"))+"；连续"+number(row,"period_count")+"节。");
        }
        if(facts.path("placements").isEmpty())out.add("这次查询没有匹配的已保存记录；不代表系统外现实中没有课。");
    }
    private void renderReadSummary(Report out,JsonNode facts) {
        var analysis=facts.path("analysis");
        if(!analysis.isObject() || !analysis.path("dailyLoads").isArray() || !facts.path("total_matching").isIntegralNumber() || analysis.path("itemCount").asLong(-1)!=facts.path("total_matching").asLong())return;
        long total=0;var blocks=new LinkedHashMap<String,Long>();var periods=new LinkedHashMap<String,Long>();
        for(var daily:analysis.path("dailyLoads")) {
            if(!daily.path("classPeriodCount").isIntegralNumber())return;total+=daily.path("classPeriodCount").asLong();
            for(var part:daily.path("partLoads")) {
                if(!part.path("classBlockCount").isIntegralNumber() || !part.path("classPeriodCount").isIntegralNumber())return;
                String name=part.path("partName").asText();blocks.merge(name,part.path("classBlockCount").asLong(),Long::sum);periods.merge(name,part.path("classPeriodCount").asLong(),Long::sum);
            }
        }
        if(periods.values().stream().mapToLong(Long::longValue).sum()!=total)return;
        out.add("完整匹配范围的原生统计："+number(analysis,"itemCount")+"个班级课块，合计"+total+"课时；统计覆盖上述完整筛选范围，不是仅对本页明细求和。");
        for(String name:List.of("上午","下午","晚上"))out.add(name+"：覆盖"+blocks.getOrDefault(name,0L)+"个班级课块，"+periods.getOrDefault(name,0L)+"课时。");
        out.add("跨时段课块可在多个时段出现，覆盖课块数不能相加当全天课块数；课时已按实际规则逐节拆分。");
    }
    private void renderResolution(Report out,JsonNode resolution) {
        if(!resolution.isObject())return;
        String query=resolution.path("query").asText();String status=resolution.path("status").asText();
        if(status.equals("resolved")) {
            String canonical=resolution.path("canonicalName").asText(resolution.path("canonical_name").asText());
            if(!canonical.isBlank())out.add("本次实体解析取得唯一登记匹配「"+field(canonical)+"」；解析本身不表示已读取课表或已确认替换对象。");
            return;
        }
        out.add("实体解析查询「"+field(query)+"」没有取得唯一完整匹配；这不是对你原文的转述。");
        var choices=new ArrayList<String>();for(var candidate:resolution.path("candidates")) {
            String name=candidate.path("name").asText(candidate.path("canonical_name").asText(candidate.path("course_name").asText()));
            if(!name.isBlank())choices.add(field(name));
        }
        if(!choices.isEmpty())out.add("仅供确认的候选："+String.join("、",choices)+"。候选不等于已替换查询对象。");
        out.add("请确认完整对象后继续；不以其它对象或整班课表替代未匹配的目标。");
    }
    private void renderCatalog(Report out,JsonNode scope,JsonNode facts) {
        out.add("**服务器来源目录："+scope.path("semester_code").asText()+"**");
        for(var source:facts.path("sources"))out.add(source.path("source").asText().equals("saved")?"- 已保存课表":source.path("source").asText().equals("latest_plan")?"- 最新已发布方案「"+field(source.path("plan_name").asText())+"」版本"+number(source,"plan_version"):"- 服务器已保存方案"+number(source,"draft_slot")+"「"+field(source.path("name").asText())+"」，版本"+number(source,"version")+"，"+(source.path("valid").asBoolean()?"有效":"当前不可用"));
        var present=new HashSet<Integer>();for(var source:facts.path("sources"))if(source.path("source").asText().equals("draft"))present.add(source.path("draft_slot").asInt());
        for(int slot=1;slot<=3;slot++)if(!present.contains(slot))out.add("本次服务器目录未提供方案位置"+slot+"的可读已保存对象，未取得该位置课表内容；不是一份0课课表。");
        out.add("目录不等于已经读取课表内容；工作台未保存的拖拽不在目录中。");
    }
    private void renderRules(Report out,JsonNode scope,JsonNode value,JsonNode facts) {
        out.add("**规则快照与当前任务排除："+field(scope.path("semester_code").asText())+"**");
        var rules=facts.path("saved_rules");var parts=rules.path("periodCounts");
        out.add("规则时段：上午"+number(parts,"morning")+"节、下午"+number(parts,"afternoon")+"节、晚上"+number(parts,"evening")+"节；不含实际钟点与休息表。");
        out.add("允许班级课程重合："+yes(rules,"allowCourseOverlap")+"；允许跨规则时段连排："+yes(rules,"allowCrossPeriod")+"。这不是学校政策或完整求解器约束清单。");
        out.add("全部当前有效任务中：自动排除"+number(facts,"automatic_excluded_count")+"项；非自动的手动排除"+number(facts,"manual_only_excluded_count")+"项。");
        for(var item:facts.path("excluded_courses"))out.add("- "+field(item.path("courseName").asText(item.path("course_name").asText("名称未提供")))+"（"+(item.path("automatic").isBoolean()?(item.path("automatic").asBoolean()?"自动":"非自动手动"):"类别未提供")+"）");
        if(value.path("truncated").asBoolean())out.add("排除明细仍有后续页，以上全量计数不受该页限制。");
    }
    private void renderProgress(Report out,JsonNode scope,JsonNode facts) {
        out.add("**任务状态："+field(scope.path("semester_code").asText())+"**");
        if(facts.path("reason").asText().equals("no_owned_task")){out.add("未找到本人在该学期创建的任务；本轮没有启动任务。");return;}
        out.add("任务"+field(scope.path("task_id").asText())+"；原生状态"+field(facts.path("status").asText())+"；已耗时"+number(facts,"elapsed_seconds")+"秒。");
        if(!facts.path("progress").isNull() && facts.path("progress").isNumber())out.add("原服务进度值"+facts.path("progress").asText()+"；运行中的值是耗时估计，不当作实际完成百分比。");
        out.add(facts.path("placement_count").isIntegralNumber()?"该任务持久结果快照包含"+number(facts,"placement_count")+"条；不等于已发布课表。":"未取得该任务自身的课节数量，不把未知当0或用当前课表填充。");
    }
    private void renderHistory(Report out,JsonNode scope,JsonNode facts) {
        out.add("**调课审计："+field(scope.path("semester_code").asText())+"**");
        out.add("本次返回"+number(facts,"returned_count")+"条；"+(facts.path("visible_total_count").isIntegralNumber()?"当前可读记录总数"+number(facts,"visible_total_count")+"条。":"当前可读总数未知。"));
        out.add(facts.path("exhaustive").asBoolean()?"本次覆盖该学期当前全部可读系统记录，不代表系统外或已删除的历史。":"本次仅为最近有限条，不能断言没有其它记录。");
        for(var row:facts.path("records"))out.add("- 记录"+number(row,"id")+"；创建人"+field(row.path("actor_name").asText("未记录"))+"；状态"+field(row.path("status").asText())+"；摘要节选「"+field(row.path("summary").asText())+"」。");
        out.add("创建人不表示撤销操作人；草稿调整按方案版本追踪，不进入此列表。本轮仅查询，没有执行撤销。");
    }
    private void renderContextBoundary(Report out,JsonNode trusted) {
        var scope=trusted.path("scope");var system=trusted.path("system_context");
        out.add("页面学期："+field(scope.path("page_semester").asText("未选定"))+"；默认读取学期："+field(scope.path("default_read_semester").asText("未选定"))+"；系统待排学期："+field(system.path("current_scheduling_semester").asText("未提供"))+"。它们不证明现实当前教学学期。");
        if(!system.path("teaching_calendar_available").asBoolean())out.add("系统未接入学校校历，无法确认当前教学周；节次不等于实际钟点或休息安排。本轮读取不包含教室安排和工作台未保存拖拽。");
        if(!trusted.path("capabilities").path("can_retrieve_policy").asBoolean())out.add("政策检索关闭，本轮没有学校排课政策证据；系统保存规则不等于学校政策或完整约束清单。");
    }
    private void renderCapabilities(Report out,JsonNode trusted,boolean hasTimetable) {
        var caps=trusted.path("capabilities");
        out.add("可读取服务器已保存课表和已保存方案草稿；看不到工作台未保存拖拽。");
        if(!hasTimetable)out.add("本轮尚未取得课表内容，不能据上下文给出具体课表数字。");
        out.add(caps.path("can_create_preview").asBoolean()?"可校验候选并生成待确认预览；真实执行仍由有权限的用户确认。":"本轮不开放调课预览。");
        out.add("本助手不直接确认、启动排课或执行撤销；政策检索关闭，没有学校教学日历时不能判断当前教学学期或教学周。");
    }

    private String renderAdvice(AgentRuntimeContexts.Context context,JsonNode advice,Map<String,Object> pending,boolean workdaysOnly) {
        if(!advice.isArray())return "";var result=new ArrayList<String>();
        for(var item:advice) {
            if(result.size()>=3)break;String kind=item.path("kind").asText();
            switch(kind) {
                case "prefer_metric" -> {
                    String ref=item.path("evidence_ref").asText(),metric=item.path("metric").asText(),direction=item.path("direction").asText();
                    if(workdaysOnly && !metric.equals("longest_free_weekday_run"))continue;
                    var proof=context.evidenceItem(ref);
                    if(proof==null || !"compare_timetables".equals(proof.get("kind")) || !Set.of("maximize","minimize").contains(direction))continue;
                    for(var observation:context.observations())if(observation.tool().equals("compare_timetables")) {
                        var nativeResult=observation.result();boolean matches=false;for(var r:nativeResult.path("evidence_refs"))if(ref.equals(r.asText()))matches=true;
                        var facts=nativeResult.path("facts");if(!matches || !facts.path("comparison_available").asBoolean() || !facts.path("same_filter_scope").asBoolean())continue;
                        for(var row:facts.path("metric_comparisons"))if(metric.equals(row.path("metric").asText()) && row.path("left").isIntegralNumber() && row.path("right").isIntegralNumber()) {
                            long left=row.path("left").longValue(),right=row.path("right").longValue();
                            String condition="假设只优先让「"+field(row.path("label").asText())+"」取"+(direction.equals("maximize")?"较大":"较小")+"值：";
                            if(left==right)result.add(condition+scope(facts.path("left").path("scope"))+"与"+scope(facts.path("right").path("scope"))+"在此指标上相同，不能据此选出更符合该单项偏好的来源。");
                            else {boolean chooseLeft=direction.equals("maximize")?left>right:left<right;var chosen=facts.path(chooseLeft?"left":"right");
                                result.add(condition+scope(chosen.path("scope"))+"符合该单项偏好；这不代表实际通勤、学习效果或调整可行性。");}
                        }
                    }
                }
                case "external_assumption" -> {
                    switch(item.path("topic").asText()) {
                        case "actual_commute" -> result.add("若实际往返是你的目标，需要另行核实住宿和其它安排；上课日不能直接代表到校或通勤次数。");
                        case "calendar_and_clock" -> result.add("若要评价现实休息或教学周，需要先核实学校校历与作息；现有规则节次不能替代这些资料。");
                        case "other_tasks" -> result.add("若还存在系统之外的其它任务，需要先补充这些条件，再判断哪种分布更适合你。");
                        default -> { }
                    }
                }
                case "verify_constraint" -> {
                    String ref=item.path("evidence_ref").asText();var proof=context.evidenceItem(ref);
                    if(proof==null || !Set.of("read_timetable","analyze_timetable","compare_timetables","check_change_candidates").contains(Objects.toString(proof.get("kind"),"")))continue;
                    result.add("若准备进一步调整，应先核对教师其它课程、完整合班和原课块连续节数，并使用原生候选校验；这条建议本身不表示调整已经可行。");
                }
                case "review_preview" -> {if(pending!=null && pending.get("actionId") instanceof String)result.add("若准备确认，请先核对上述实际预览中的课程、班级与起止节次；是否执行由你决定。");}
                case "clarify_priority" -> result.add("若尚未确定优先目标，可先在连续空闲、上课日数量和每日负载之间明确取舍；本条不替你假定偏好。");
                default -> { }
            }
        }
        return String.join("\n\n",new LinkedHashSet<>(result));
    }
    private static int priority(String tool){return switch(tool){case "compare_timetables"->0;case "analyze_timetable"->1;case "read_timetable"->2;case "resolve_entities"->8;default->4;};}
    static String scope(JsonNode scope) {
        var values=new ArrayList<String>();String code=scope.path("semester_code").asText();if(!code.isBlank())values.add(field(code));
        if(scope.path("source").asText().equals("draft"))values.add("服务器已保存方案"+number(scope,"draft_slot")+"「"+field(scope.path("draft_name").asText("名称未提供"))+"」版本"+number(scope,"draft_version"));
        else if(scope.path("source").asText().equals("saved"))values.add("已保存课表");
        else if(scope.path("source").asText().equals("latest_plan"))values.add("最新已发布方案「"+field(scope.path("plan_name").asText())+"」版本"+number(scope,"plan_version"));
        for(String key:List.of("class_name","teacher_name","course_name"))if(!scope.path(key).asText().isBlank())values.add(field(scope.path(key).asText()));
        if(scope.path("course_id").isIntegralNumber())values.add("课程编号"+scope.path("course_id").asText());
        int day=scope.path("day").asInt(-1);if(day>=0 && day<=7)values.add(DAYS.get(day));
        return String.join(" · ",values);
    }
    private static String runs(JsonNode runs){if(!runs.isArray())return "未提供区间，不用长度猜起止";if(runs.isEmpty())return "无";var list=new ArrayList<String>();for(var run:runs)list.add(field(run.path("label").asText())+"（"+number(run,"dayCount")+"天）");return String.join("、",list);}
    private static String days(JsonNode values){if(!values.isArray())return "未提供";if(values.isEmpty())return "无";var list=new ArrayList<String>();for(var value:values)if(value.isInt() && value.asInt()>=1 && value.asInt()<=7)list.add(DAYS.get(value.asInt()));return String.join("、",list);}
    private static String integers(JsonNode values){if(!values.isArray())return "未提供";if(values.isEmpty())return "无";var list=new ArrayList<String>();for(var value:values)if(value.isIntegralNumber())list.add(value.asText());return String.join("、",list);}
    private static String number(JsonNode value,String key){return value.path(key).isNumber()?value.path(key).asText():"未提供";}
    private static String yes(JsonNode value,String key){return value.path(key).isBoolean()?(value.path(key).asBoolean()?"是":"否"):"未提供";}
    private static String field(String text){return block(text).replace('\n',' ').replace('\r',' ');}
    private static String block(String text){return Objects.toString(text,"").replace("\\","\\\\").replace("`","\\`").replace("*","\\*").replace("_","\\_").replace("[","\\[").replace("]","\\]").replace("<","\\<").replace(">","\\>").replace("|","\\|").replace("#","\\#");}
    private static final class Report {
        final int limit;final StringBuilder text=new StringBuilder();boolean omitted;
        Report(int limit){this.limit=limit;}
        void add(String line){if(omitted || line==null || line.isBlank())return;if(text.length()+line.length()+2>limit){omitted=true;return;}if(!text.isEmpty())text.append("\n\n");text.append(line);}
        String finish(){return "**本轮事实（系统记录）**\n\n"+text+(omitted?"\n部分明细未展开，可缩小范围继续查询；没有按展示片段推断完整范围。":"");}
    }
}
