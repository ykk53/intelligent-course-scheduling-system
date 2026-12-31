package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.system.dto.ScheduleRules;

import java.util.*;
import java.util.function.BooleanSupplier;

/** Deterministic construction for full-semester scheduling. Original pins, legal ranges and scoring are unchanged. */
final class SemesterPositionSeeder {
    // Construction heuristics only. Do not change Timefold's configured score levels.
    private static final int KEEP_ANCHOR=30_000, RETURN_TO_ANCHOR=25_000;
    private static final int EVENING_UNIT=240, MIXED_CAMPUS_DAY=350;
    private static final int MAX_DISPLACEMENTS=8, MAX_BLOCKERS=4;
    private final TimetableSolution copy;
    private final ScheduleRules rules;
    private final long deadline;
    private final BooleanSupplier stopped;
    private final List<Block> fixed=new ArrayList<>(), free=new ArrayList<>();
    private final Map<Long,int[]> groups=new HashMap<>(),teachers=new HashMap<>(),sites=new HashMap<>();
    private final int[] parts=new int[3];
    private final int[] load=new int[5];
    private final Map<int[],int[]> dailyUnits=new IdentityHashMap<>();
    private final Random order;

    private static final class Block {
        final Lesson lesson;
        final int[][] classes;
        final int[] teacher,visits;
        final int campus;
        // Per-teacher counts, two campuses per day. Only the first visit to the
        // second campus adds a teacher-day. Removing one of several visits keeps the rest.
        int crossing(Timeslot slot) {
            if(campus<0)return 0;
            int offset=2*(slot.getDayOfWeek()-1);
            return visits[offset+campus]==0 && visits[offset+1-campus]>0?1:0;
        }
        final Timeslot anchor;
        final List<Timeslot> range;
        final int span;
        int displaced;
        List<Block> neighbors;
        boolean shared(Block other){
            if(teacher==other.teacher)return true;
            for(var a:classes)for(var b:other.classes)if(a==b)return true;
            return false;
        }
        Block(Lesson lesson,int[][] classes,int[] teacher,int[] visits) {
            this.visits=visits;
            var site=lesson.getTeacherId()==null?null:TimetableConstraintProvider.campus(lesson);
            campus=site==null?-1:("下沙".equals(site)?0:1);
            this.lesson=lesson;
            this.classes=classes;
            this.teacher=teacher;
            anchor=lesson.getTimeslot();
            range=lesson.getTimeslotRange();
            span=lesson.getSpanUnits();
        }
        int mask(Timeslot t){return ((1<<span)-1)<<(t.getPeriodNumber()-1);}
        boolean available(Timeslot t) {
            int d=t.getDayOfWeek()-1,mask=mask(t);
            if((teacher[d]&mask)!=0)return false;
            for(var group:classes)if((group[d]&mask)!=0)return false;
            return true;
        }
        boolean conflicts(Block other,Timeslot slot) {
            var t=other.lesson.getTimeslot();
            if(t==null || !slot.getDayOfWeek().equals(t.getDayOfWeek()) || (mask(slot)&other.mask(t))==0)return false;
            return shared(other);
        }
    }

    private SemesterPositionSeeder(TimetableSolution input,int attempt,long deadline,BooleanSupplier stopped) {
        copy=TimetableSearchSupport.copy(input);
        this.deadline=deadline;this.stopped=stopped;
        order=new Random(20261222L+attempt);
        rules=copy.getLessons().get(0).getScheduleRules();
        for(int i=1;i<=rules.totalPeriods();i++)parts[rules.partOf(i)]|=1<<(i-1);
        for(var l:copy.getLessons()) {
            int[][] classes=l.getClassGroupIdSet().stream().map(k->groups.computeIfAbsent(k,id->new int[5])).toArray(int[][]::new);
            var teacher=l.getTeacherId()==null?new int[5]:teachers.computeIfAbsent(l.getTeacherId(),id->new int[5]);
            var b=new Block(l,classes,teacher,sites.computeIfAbsent(l.getTeacherId(),id->new int[10]));
            if(l.isPinned())fixed.add(b);
            else {free.add(b);l.setTimeslot(null);}
        }
        free.sort(Comparator.comparingLong(b->SemesterQuality.course(b.lesson)));
        Collections.shuffle(free,order);
    }

    static TimetableSolution build(TimetableSolution input,int attempt,long deadline,BooleanSupplier stopped) {
        if(input.getLessons().isEmpty() || input.getLessons().size()>1000
                || input.getLessons().get(0).getScheduleRules().totalPeriods()>30
                || stopped.getAsBoolean() || System.nanoTime()>=deadline)return null;
        return new SemesterPositionSeeder(input,attempt,deadline,stopped).construct();
    }

    // Replay only the winning deterministic seed on a private copy. This lets us
    // keep the validated solution untouched and discard all work on cancellation.
    static TimetableSolution rebalance(TimetableSolution input,int attempt,long deadline,BooleanSupplier stopped) {
        var search=new SemesterPositionSeeder(input,attempt,deadline,stopped);
        if(search.construct()==null)return null;
        search.polishing=true;
        var paired=new HashSet<Long>();
        for(var pair:search.copy.getUnboundTheoryLabPreferences()){
            paired.add(pair.theoryCourseId());
            paired.add(pair.labCourseId());
        }
        // Do not split preference pairs when distributing load over the week.
        search.free.removeIf(block->{
            if(!paired.contains(SemesterQuality.course(block.lesson)))return false;
            search.fixed.add(block);
            return true;
        });
        if(search.improve()==null)return null;
        search.polish();
        return search.expired()?null:search.copy;
    }

    private boolean expired(){return stopped.getAsBoolean() || Thread.currentThread().isInterrupted() || System.nanoTime()>=deadline;}

    private void place(Block block,Timeslot t) {
        int day=t.getDayOfWeek()-1,mask=block.mask(t);
        block.lesson.setTimeslot(t);
        block.teacher[day]|=mask;
        for(var group:block.classes){
            group[day]|=mask;
            dailyUnits.computeIfAbsent(group,k->new int[5])[day]+=block.span;
        }
        load[day]+=block.span;
        if(block.campus>=0)block.visits[day*2+block.campus]++;
    }
    // Movable blocks are inserted only into free cells, so clearing one cannot clear another.
    private void remove(Block block) {
        var t=block.lesson.getTimeslot();
        int day=t.getDayOfWeek()-1,mask=block.mask(t);
        block.teacher[day]&=~mask;
        for(var group:block.classes){
            group[day]&=~mask;
            dailyUnits.get(group)[day]-=block.span;
        }
        load[day]-=block.span;
        if(block.campus>=0)block.visits[day*2+block.campus]--;
        block.lesson.setTimeslot(null);
    }

    private void reserveAlternatingWeeks() {
        var shared=new LinkedHashSet<Block>();
        for(int i=0;i<free.size();i++) {
            if(expired())return;
            var b=free.get(i);
            if(b.anchor==null || !b.range.contains(b.anchor) || !b.available(b.anchor))continue;
            for(int j=i+1;j<free.size();j++){
                var other=free.get(j);
                if(other.anchor==null || !other.range.contains(other.anchor) || !other.available(other.anchor))continue;
                if(!other.anchor.getDayOfWeek().equals(b.anchor.getDayOfWeek()) || (b.mask(b.anchor)&other.mask(other.anchor))==0)continue;
                if(b.teacher!=other.teacher && Collections.disjoint(b.lesson.getClassGroupIdSet(),other.lesson.getClassGroupIdSet()))continue;
                if(com.icss.backend.modules.course.util.PublicCourseSupport.disjointPublicWeeks(
                        b.lesson.getTeachingTask().getCourse(),other.lesson.getTeachingTask().getCourse())){
                    shared.add(b);
                    shared.add(other);
                }
            }
        }
        // A-B and B-C being disjoint does not imply A-C are disjoint. Only
        // reserve a block if it is compatible with every earlier reservation.
        // This is construction-local. Timefold still sees the original pins.
        for(var b:shared) {
            if(expired())return;
            boolean conflict=false;
            for(var prior:fixed)if(b.conflicts(prior,b.anchor) &&
                    !com.icss.backend.modules.course.util.PublicCourseSupport.disjointPublicWeeks(
                            b.lesson.getTeachingTask().getCourse(),prior.lesson.getTeachingTask().getCourse())){
                conflict=true;
                break;
            }
            if(!conflict){
                place(b,b.anchor);
                fixed.add(b);
                free.remove(b);
            }
        }
    }
    private TimetableSolution construct() {
        for(var b:fixed)place(b,b.anchor);
        reserveAlternatingWeeks();
        for(var b:free)if(b.anchor!=null && b.range.contains(b.anchor) && b.available(b.anchor))place(b,b.anchor);
        for(int n=0;n<free.size()*3 && !expired();n++) {
            Block chosen=null;
            int fewest=Integer.MAX_VALUE;
            for(var b:free) {
                if(b.lesson.getTimeslot()!=null)continue;
                int count=0;
                for(var t:b.range)if(b.available(t) && ++count>fewest)break;
                if(count<fewest || count==fewest && b.span>chosen.span) {
                    chosen=b;fewest=count;
                    if(count==0)break;
                }
            }
            if(chosen==null)return improve();
            if(fewest==0) {
                if(!displace(chosen))return null;
                continue;
            }
            Timeslot best=null;
            int bestCost=Integer.MAX_VALUE;
            for(var t:chosen.range)if(chosen.available(t)){
                int value=cost(chosen,t);
                if(value<bestCost){bestCost=value;best=t;}
            }
            place(chosen,best);
        }
        return null;
    }

    private boolean displace(Block chosen) {
        int bestCost=Integer.MAX_VALUE;
        Timeslot best=null;
        List<Block> blockers=List.of();
        outer:for(var t:chosen.range){
            for(var b:fixed)if(chosen.conflicts(b,t))continue outer;
            var hits=new ArrayList<Block>();
            int value=cost(chosen,t);
            for(var b:free)if(chosen.conflicts(b,t)){
                if(b.displaced>=MAX_DISPLACEMENTS || hits.size()>=MAX_BLOCKERS)continue outer;
                hits.add(b);
                // A block already displaced from its saved position costs no extra move.
                value+=1500+2000*b.displaced+(b.lesson.getTimeslot().equals(b.anchor)?KEEP_ANCHOR:0);
            }
            if(value<bestCost){bestCost=value;best=t;blockers=hits;}
        }
        if(best==null)return false;
        for(var b:blockers){remove(b);b.displaced++;}
        place(chosen,best);
        return true;
    }

    // Compare placements against the same occupancy with this lesson removed.
    // Reduce interior gaps first. Then protect saved positions, campus days and leading gaps before preferring daytime.
    private record Change(int gaps,int moves,int evening,int crossing,int leading,int balance)
            implements Comparable<Change> {
        Change negate(){return new Change(-gaps,-moves,-evening,-crossing,-leading,-balance);}
        Change plus(Change other) {
            return new Change(gaps+other.gaps,moves+other.moves,evening+other.evening,
                    crossing+other.crossing,leading+other.leading,balance+other.balance);
        }
        public int compareTo(Change other) {
            int result=Integer.compare(gaps,other.gaps);
            if(result==0)result=Integer.compare(moves,other.moves);
            if(result==0)result=Integer.compare(crossing,other.crossing);
            if(result==0)result=Integer.compare(leading,other.leading);
            if(result==0)result=Integer.compare(evening,other.evening);
            if(result==0)result=Integer.compare(balance,other.balance);
            return result;
        }
    }
    private Change change(Block b,Timeslot t) {
        int day=t.getDayOfWeek()-1,mask=b.mask(t),gaps=0,leading=0;
        // Increment of the weekly sum of squares (constant span² cancels)
        // plus the class-specific pair products. Count lessons, even across disjoint weeks.
        int balance=polishing?2*load[day]*b.span*TimetableScorePolicy.WEEKLY_LOAD_WEIGHT:0;
        for(var group:b.classes) {
            int current=group[day];
            balance+=polishing?dailyUnits.get(group)[day]*b.span*TimetableScorePolicy.CLASS_DAILY_LOAD_WEIGHT:Integer.bitCount(current)*b.span;
            for(int part:parts)if((part&mask)!=0){
                int before=current&part,after=(current|mask)&part;
                gaps+=holes(after)-holes(before);
                leading+=leading(after,part)-leading(before,part);
            }
        }
        return new Change(gaps,b.anchor==null || b.anchor.equals(t)?0:1,
                b.classes.length*Integer.bitCount(mask&parts[2]),b.crossing(t),leading,balance);
    }
    private static int holes(int occupied) {
        return occupied==0?0:32-Integer.numberOfLeadingZeros(occupied)-Integer.numberOfTrailingZeros(occupied)-Integer.bitCount(occupied);
    }
    private static int leading(int occupied,int part) {
        return occupied!=0 && Integer.numberOfTrailingZeros(occupied)==Integer.numberOfTrailingZeros(part)+1?1:0;
    }

    private TimetableSolution improve() {
        for(int pass=0;pass<5;pass++){
            boolean changed=false;
            for(var block:free) {
                if(expired())return null;
                var current=block.lesson.getTimeslot();
                remove(block);
                Timeslot best=current;
                var delta=change(block,current);
                for(var t:block.range)if(block.available(t)){
                    var choice=change(block,t);
                    if(choice.compareTo(delta)<0){best=t;delta=choice;}
                }
                place(block,best);
                changed|=!current.equals(best);
            }
            if(!changed)break;
        }
        return recover();
    }
    // With one blocker, compare the sum of incremental changes in insertion order.
    // Shared classes are counted once even when both blocks use the same day.
    private boolean exchange(Block b,Timeslot destination) {
        var from=b.lesson.getTimeslot();
        if(from.equals(destination))return false;
        for(var f:fixed)if(b.conflicts(f,destination))return false;
        Block other=null;
        for(var x:free)if(x!=b && b.conflicts(x,destination)){
            if(other!=null)return false;
            other=x;
        }
        remove(b);
        var before=change(b,from);
        if(other==null){
            boolean better=change(b,destination).compareTo(before)<0;
            place(b,better?destination:from);
            return better;
        }
        var old=other.lesson.getTimeslot();
        remove(other);
        before=before.plus(change(other,old));
        var first=change(b,destination);
        place(b,destination);
        Timeslot selected=null;
        for(var slot:other.range)if(other.available(slot)){
            var next=first.plus(change(other,slot));
            if(next.compareTo(before)<0){selected=slot;before=next;}
        }
        if(selected!=null){
            place(other,selected);
            return true;
        }
        remove(b);
        place(b,from);
        place(other,old);
        return false;
    }

    private boolean polishing;
    private TimetableSolution recover() {
        for(int pass=0;pass<3;pass++){
            boolean changed=false;
            for(var b:free){
                if(expired())return null;
                if(b.anchor!=null && b.range.contains(b.anchor))changed|=exchange(b,b.anchor);
            }
            for(var b:free){
                if(expired())return null;
                if(b.lesson.getTimeslot().equals(b.anchor))continue;
                for(var t:b.range)if((b.mask(t)&parts[2])==0 && exchange(b,t)){changed=true;break;}
            }
            if(!changed)break;
        }
        return copy;
    }

    // Search a small connected set of displacements. Each edge is undone before trying
    // the next one, including on expiry. A partial assignment is never published.
    private static final int MAX_CHAIN=5;
    private final class Chain {
        private final List<Block> pending=new ArrayList<>();
        private final List<Timeslot> path=new ArrayList<>();
        private List<Block> members;
        private List<Timeslot> result;
        private int budget;
        private Change best=new Change(0,0,0,0,0,0);

        boolean tryMove(Block b,Timeslot slot,int nodes) {
            budget=nodes;
            var old=b.lesson.getTimeslot();
            remove(b);
            pending.add(b);
            visit(b,slot,change(b,old).negate());
            if(result==null){place(b,old);return false;}
            for(var x:members)if(x!=b)remove(x);
            for(int i=0;i<members.size();i++)place(members.get(i),result.get(i));
            return true;
        }

        private void visit(Block b,Timeslot slot,Change delta) {
            int mark=pending.size();
            if(!b.available(slot)){
                if(mark>=MAX_CHAIN)return;
                for(var x:b.neighbors)if(b.conflicts(x,slot)){
                    if(x.neighbors==null || x.lesson.getTimeslot().equals(x.anchor) || pending.contains(x) || pending.size()>=MAX_CHAIN){
                        pending.subList(mark,pending.size()).clear();
                        return;
                    }
                    pending.add(x);
                }
            }
            var old=new Timeslot[pending.size()-mark];
            for(int i=mark;i<pending.size();i++){
                var x=pending.get(i);
                old[i-mark]=x.lesson.getTimeslot();
                remove(x);
                delta=delta.plus(change(x,old[i-mark]).negate());
            }
            delta=delta.plus(change(b,slot));
            place(b,slot);
            path.add(slot);
            budget--;
            if(path.size()==pending.size()) {
                if(delta.gaps<=0 && delta.moves<=0 && delta.crossing<=0 && delta.evening<=0 && delta.leading<=0 && delta.balance<=0
                        && delta.compareTo(best)<0){
                    result=List.copyOf(path);members=List.copyOf(pending);best=delta;
                }
            } else if(budget>0 && !expired()) {
                Block next=pending.get(path.size());
                for(int pass=0;pass<2 && budget>0;pass++){
                    for(var t:next.range) {
                        if(next.available(t)==(pass==0))visit(next,t,delta);
                        if(budget<=0)break;
                    }
                }
            }
            path.remove(path.size()-1);
            remove(b);
            for(int i=mark;i<pending.size();i++)place(pending.get(i),old[i-mark]);
            pending.subList(mark,pending.size()).clear();
        }
    }

    private void polish() {
        for(var b:free){
            if(expired())return;
            b.neighbors=new ArrayList<>();
            for(var other:fixed)if(b.shared(other))b.neighbors.add(other);
            for(var other:free)if(b!=other && b.shared(other))b.neighbors.add(other);
        }
        for(int pass=0;pass<5;pass++){
            boolean changed=false;
            for(var b:free){
                if(expired())return;
                if(b.anchor!=null && !b.anchor.equals(b.lesson.getTimeslot()) && b.range.contains(b.anchor))
                    changed|=new Chain().tryMove(b,b.anchor,500);
            }
            for(var b:free){
                var old=b.lesson.getTimeslot();
                if(old.equals(b.anchor))continue;
                boolean mixed=b.campus>=0 && b.visits[(old.getDayOfWeek()-1)*2+1-b.campus]>0;

                for(var t:b.range){
                    if(expired())return;
                    if((b.mask(t)&parts[2])==0 && (!mixed || b.crossing(t)==0 && !t.getDayOfWeek().equals(old.getDayOfWeek()))
                            && new Chain().tryMove(b,t,500)){
                        changed=true;
                        break;
                    }
                }
            }
            if(!changed)break;
        }
    }

    private int cost(Block b,Timeslot t) {
        int day=t.getDayOfWeek()-1,mask=b.mask(t);
        int value=load[day]+order.nextInt(45)+MIXED_CAMPUS_DAY*b.crossing(t);
        if(t.equals(b.anchor))value-=RETURN_TO_ANCHOR;
        for(var group:b.classes){
            int current=group[day];
            value+=6*Integer.bitCount(current)*b.span+EVENING_UNIT*Integer.bitCount(parts[2]&mask);
            for(int part:parts)if((part&mask)!=0)
                value+=compactness((current|mask)&part,part)-compactness(current&part,part);
        }
        return value;
    }
    private static int compactness(int occupied,int part) {
        if(occupied==0)return 0;
        return 800*holes(occupied)+100*leading(occupied,part);
    }
}
