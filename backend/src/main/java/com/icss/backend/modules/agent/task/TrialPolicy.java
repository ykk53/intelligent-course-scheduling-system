package com.icss.backend.modules.agent.task;

import com.icss.backend.modules.schedule.optimization.OptimizationContracts.Candidate;
import java.util.*;
import java.util.regex.Pattern;

/** Acceptance goals outside RC1. Only consume fully understood global clauses.
 * Teacher/course-specific constraints always go to the native compiler. */
public record TrialPolicy(String remaining,boolean gaps,boolean evening,boolean moves,boolean stableGaps,
                          boolean stableEvening,Integer gapCap,Integer eveningCap,Integer moveCap,int budget) {
    public record Observation(long revision,int round,int gaps,int evening,int moved,long overlaps,long millis,
                              boolean retained,String reason) {}
    private static final Pattern BOUND=Pattern.compile("(?:最多|至多|不(?:能)?超过|控制在|不多于)(\\d{1,4})(?:节|个|个课块|个以内|节以内|个课块以内)?");
    static TrialPolicy parse(String goal) {
        var other=new ArrayList<String>();
        boolean g=false,e=false,m=false,sg=false,se=false,repeat=false;
        Integer gc=null,ec=null,mc=null;
        for(String piece:TaskPlanner.requirements(Objects.toString(goal,"")).split("[，,；;。\\n]")){
            String p=piece.replaceAll("\\s","").replace("空挡","空档");
            if(p.isEmpty())continue;
            if(p.matches("(?:请|麻烦)?(?:帮我)?(?:把|将)?(?:本学期|这学期|这个学期|下学期)?的?(?:课|课程|课表)(?:都|全部|重新)?(?:排好|排一下|重排|重新排一下|重新排好)"))continue;
            if(p.matches("(?:如果|若)?(?:有|还有)(?:班级)?空档(?:就|再)?(?:反复|继续)?优化")){repeat=true;g=true;continue;}
            if(p.matches("(?:不要|不能|不允许|不得|别)(?:再)?增加晚课(?:节数)?")){e=true;se=true;continue;}
            if(p.matches("(?:最多|至多)(?:移动|调整)[0-9]{1,4}(?:个)?课块")){
                mc=min(mc,Integer.parseInt(p.replaceAll("[^0-9]","")));m=true;continue;
            }
            if(p.matches("(?:效果不好就)?(?:继续|反复|多轮|多次|再)(?:试排|调优|优化|尝试)|(?:自动|智能)?优化课表|(?:尽量|继续)?优化|(?:最后)?(?:给我|生成|输出)(?:一份)?(?:结果|对比|优化|排课)?报告")){
                repeat=true;continue;
            }
            String label=p.replaceFirst("^(?:并且|同时|并|还要|且|希望|请)?(?:优先|尽可能|尽量)?(?:减少|降低|压缩|控制|消除|避免|少排|优化|清零)?","");
            var parts=Pattern.compile("^(班级空档|空档|晚课节数|晚课|移动课块数量|移动课块数|移动课块|移动数量|移动)(.*)$").matcher(label);
            if(!parts.matches()){other.add(piece);continue;}
            String metric=parts.group(1),suffix=parts.group(2);
            boolean stable=suffix.matches("(?:不能|不要|不得|不允许|不可|不|别)(?:再)?(?:增加|增多|变多|上升)");
            var cap=BOUND.matcher(suffix);
            Integer max=cap.matches()?Integer.valueOf(cap.group(1)):null;
            if(suffix.matches("为0|为零|清零|必须为零"))max=0;
            if(!(stable||max!=null||suffix.matches("(?:尽量|尽可能)?(?:越少越好|少一点|少|减少|减少一些|稳定|保持稳定|最少|消除)?"))){
                other.add(piece);continue;
            }
            if(metric.contains("空档")){g=true;sg|=stable;gc=min(gc,max);}
            else if(metric.contains("晚课")){e=true;se|=stable;ec=min(ec,max);}
            else {m=true;mc=min(mc,stable?Integer.valueOf(0):max);}
        }
        return new TrialPolicy(String.join("；",other),g,e,m,sg,se,gc,ec,mc,repeat?3:g||e||m?2:1);
    }
    private static Integer min(Integer a,Integer b){if(a==null)return b;if(b==null)return a;return Math.min(a,b);}
    List<String> violations(Candidate c) {
        var result=new ArrayList<String>();
        if(stableGaps&&c.after().gaps()>c.before().gaps()||gapCap!=null&&c.after().gaps()>gapCap)
            result.add("班级空档 "+c.after().gaps()+" 节，超过约定范围");
        if(stableEvening&&c.after().eveningUnits()>c.before().eveningUnits()||eveningCap!=null&&c.after().eveningUnits()>eveningCap)
            result.add("晚课 "+c.after().eveningUnits()+" 节，超过约定范围");
        if(moveCap!=null&&c.moved()>moveCap)result.add("移动 "+c.moved()+" 个课块，超过上限 "+moveCap);
        return result;
    }
    boolean prefer(Candidate next,Candidate best,long overlap,long priorOverlap) {
        if(best==null)return true;
        if(overlap>priorOverlap)return false;
        var n=next.after();var b=best.after();
        if(n.taskCount()!=b.taskCount()||n.totalUnits()!=b.totalUnits())return false;
        if(!violations(best).isEmpty() && violations(next).isEmpty())return true;
        if(n.gaps()>b.gaps()||n.eveningUnits()>b.eveningUnits()||next.moved()>best.moved())return false;
        return n.gaps()<b.gaps()||n.eveningUnits()<b.eveningUnits()||next.moved()<best.moved()||overlap<priorOverlap;
    }
    boolean another(int rounds,Candidate best,boolean improved) {
        if(!improved||rounds>=budget)return false;
        if(!violations(best).isEmpty())return true;
        return (gaps||budget==3)&&best.after().gaps()>0 ||
                (moves||budget==3)&&best.moved()>0 || (evening||budget==3)&&best.after().eveningUnits()>0;
    }
}