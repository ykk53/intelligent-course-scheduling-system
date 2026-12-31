package com.icss.backend.modules.schedule.optimization;

import com.icss.backend.common.exception.BusinessException;
import java.util.*;
import java.util.regex.Pattern;

import com.icss.backend.modules.schedule.requirements.RequirementCompiler;
import static com.icss.backend.modules.schedule.requirements.RequirementContracts.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

/** Exact weekly bans remain available when the model is offline. No fuzzy object selection. */
final class TrialTimeRequirements {
    private TrialTimeRequirements() {}
    private static final Pattern BAN=Pattern.compile(
            "^(?:增加|新增|补充)?(.{0,100}?)(?:每)?(?:周|星期)([一二三四五])"+
            "(上午|下午|晚上|全天)?(?:禁止排课|禁排|不排课|不能排课|都开会|开会)[。；，,;]?$");

    static Optional<Parsed> parse(String text,List<Candidate> candidates) {
        List<Suggestion> rules=new ArrayList<>();
        List<Coverage> coverage=new ArrayList<>();
        for(var fragment:RequirementCompiler.fragments(text)) {
            var match=BAN.matcher(fragment);
            if(!match.matches())return Optional.empty();
            String who=match.group(1).trim();
            if(who.isEmpty() && fragment.contains("开会"))throw new BusinessException(4002,"请补充开会教师或班级的完整名称");
            ScopeType scope=ScopeType.ALL;
            if(!who.isEmpty() && !who.equals("全部课程")) {
                var matches=candidates.stream().filter(c->c.type()!=ScopeType.ALL && c.name().equals(who)).toList();
                if(matches.size()!=1) {
                    String prefix=who.replaceFirst("老师$","");
                    var names=candidates.stream().filter(c->c.type()==ScopeType.TEACHER && !prefix.isBlank()
                            && c.name().startsWith(prefix)).map(Candidate::name).distinct().sorted().limit(8).toList();
                    if(!names.isEmpty())throw new BusinessException(4002,"请在完整目标中使用教师全名。可核对："+String.join("、",names));
                    return Optional.empty();
                }
                scope=matches.get(0).type();
            }
            int day="一二三四五".indexOf(match.group(2))+1;
            Part part=switch(Objects.toString(match.group(3),"")) {
                case "上午" -> Part.MORNING;
                case "下午" -> Part.AFTERNOON;
                case "晚上" -> Part.EVENING;
                default -> Part.ALL;
            };
            rules.add(new Suggestion(Kind.FORBID_TIME,Direction.AVOID,scope,scope==ScopeType.ALL?"":who,
                    List.of(new Window(day,part,null,null)),Priority.MUST,null,fragment,"明确的每周禁排时段"));
            coverage.add(new Coverage(fragment,CoverageStatus.MAPPED,"已匹配明确禁排"));
        }
        return Optional.of(new Parsed(rules,List.of(),coverage));
    }
}
