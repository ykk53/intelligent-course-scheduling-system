package com.icss.backend.modules.course.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Immutable task-source times; current placements are stored separately. */
public final class TaskTimeSupport {
    private TaskTimeSupport() { }
    private static final Pattern TIME=Pattern.compile("(?:星期|周)([一二三四五六日天])第?([0-9,\\-]+)节\\{([^{}]+)}");
    private static final Pattern RANGE=Pattern.compile("([0-9]+)(?:-([0-9]+))?");
    public record Time(int day,int start,int span,List<Integer> weeks) { }
    public static List<Time> occurrences(String input) {
        record Slot(int day,int start,int span) { }
        Map<Slot,Set<Integer>> groups=new LinkedHashMap<>();
        for(var time:parse(input))groups.computeIfAbsent(new Slot(time.day(),time.start(),time.span()),ignored -> new TreeSet<>()).addAll(time.weeks());
        return groups.entrySet().stream().map(e -> new Time(e.getKey().day(),e.getKey().start(),e.getKey().span(),List.copyOf(e.getValue()))).toList();
    }
    public static String text(Time time) {
        return "星期"+"一二三四五六日".charAt(time.day()-1)+"第"+time.start()+"-"+(time.start()+time.span()-1)+"节{"+weeks(time.weeks())+"}";
    }
    public static String normalize(String input) {
        return Normalizer.normalize(Objects.toString(input,""),Normalizer.Form.NFKC)
                .replaceAll("(?U)\\s+","").replace('；',';').replace('，',',').replace('、',',')
                .replace('～','-').replace('~','-').replace('—','-').replace('–','-').replace("至","-");
    }
    public static List<Time> parse(String input) {
        String text=normalize(input);if(text.isEmpty())return List.of();
        if(text.length()>4000)throw invalid();
        var result=new LinkedHashSet<Time>();
        for(String part:text.split(";",-1)) {
            var matcher=TIME.matcher(part);if(!matcher.matches())throw invalid();
            int day="一二三四五六日".indexOf(matcher.group(1).replace('天','日'))+1;
            var weeks=numbers(matcher.group(3).replace("周",""),60);
            for(String period:matcher.group(2).split(",",-1)) {
                var units=numbers(period,99);
                result.add(new Time(day,units.get(0),units.size(),weeks));
            }
        }
        return result.stream().sorted(Comparator.comparingInt(Time::day).thenComparingInt(Time::start)
                .thenComparing(t->t.weeks().toString())).toList();
    }
    private static List<Integer> numbers(String text,int max) {
        var values=new TreeSet<Integer>();boolean odd=text.contains("单"),even=text.contains("双");
        if(odd && even)throw invalid();
        text=text.replace("(单)","").replace("(双)","").replace("单","").replace("双","");
        for(String part:text.split(",",-1)) {
            var m=RANGE.matcher(part);if(!m.matches())throw invalid();
            int first,last;try {first=Integer.parseInt(m.group(1));last=m.group(2)==null?first:Integer.parseInt(m.group(2));}
            catch(NumberFormatException error){throw invalid();}
            if(first<1 || last<first || last>max)throw invalid();
            for(int i=first;i<=last;i++)if(!odd && !even || odd && i%2==1 || even && i%2==0)values.add(i);
        }
        if(values.isEmpty())throw invalid();return List.copyOf(values);
    }
    public static String weeks(Collection<Integer> weeks) {
        var sorted=weeks.stream().distinct().sorted().toList();var parts=new ArrayList<String>();
        for(int i=0;i<sorted.size();i++) {
            int start=sorted.get(i),last=start;while(i+1<sorted.size() && sorted.get(i+1)==last+1)last=sorted.get(++i);
            parts.add(start==last?""+start:start+"-"+last);
        }
        return String.join(",",parts)+"周";
    }
    public static String type(String input) {
        String value=normalize(input).replace("课","");
        return switch(value) {
            case "" -> null;
            case "理论" -> "理论";
            case "实验" -> "实验";
            case "实践","实训" -> "实践";
            case "实验/实践" -> "实验/实践";
            default -> throw new BusinessException(4002,"学时类型须为理论、实验或实践");
        };
    }
    public static boolean experimental(Course course) {
        return course.getTaskHourType()==null ? Objects.toString(course.getTeachingClass(),"").endsWith("A")
                : !course.getTaskHourType().equals("理论");
    }
    private static BusinessException invalid() {
        return new BusinessException(4002,"上课时间格式无效，请使用星期一第1-2节{1-16周}，多段用分号分隔");
    }
}
