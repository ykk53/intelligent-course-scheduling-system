package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.agent.task.TaskTrials;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.optimization.OptimizationTimetable;
import com.icss.backend.modules.schedule.requirements.RequirementSet;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskGapRepairTest {
    static final ObjectMapper MAPPER=new ObjectMapper().findAndRegisterModules();
    static final OptimizationTimetable TABLES=new OptimizationTimetable(
            ScoreManager.create(SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig())),
            new RequirementContextService(null,null,null,null,null,null,null,null,null,MAPPER));

    private Candidate verify(Snapshot s,TimetableSolution solution){
        return TABLES.validate(s,TABLES.placements(solution),s.request().requestedCourseIds(),"试排",1);
    }

    private SemesterQuality quality(Snapshot s){
        var saved=new HashMap<Long,SemesterQuality.Position>();
        OptimizationTimetable.positions(s.baselines().workbench()).forEach((id,p)->saved.put(id,
                new SemesterQuality.Position(OptimizationTimetable.DAYS.indexOf(p.getDay())+1,p.getStartUnit())));
        return new SemesterQuality(saved,true,false,solution->BendableLongScore.parseScore(verify(s,solution).score()));
    }

    private PlacementDTO place(long id,int day,int start,int span) {
        var p=new PlacementDTO();
        p.setCourseId(id);p.setClassName("甲");p.setDay(OptimizationTimetable.DAYS.get(day-1));
        p.setStartUnit(start);p.setSpan(span);
        return p;
    }
    private Snapshot fixture(List<PlacementDTO> saved,List<PlacementDTO> extra,Set<Long> locked) {
        var tasks=new ArrayList<TaskFact>();
        var pending=new TreeSet<Long>();
        var all=new ArrayList<>(saved);all.addAll(extra);
        for(var p:all){
            long id=p.getCourseId();
            tasks.add(new TaskFact(id,id,"课"+id,null,"理论","教师"+id,id,"本部",false,p.getSpan(),Map.of("甲",1L),"1-16"));
        }
        extra.forEach(p->pending.add(p.getCourseId()));
        var req=new Prepare("session","request","term",Mode.INSERT,"",pending,locked,true,12,1000L,"",null);
        List<Slot> slots=new ArrayList<>();
        for(int d=1;d<=5;d++)for(int p=1;p<=12;p++)slots.add(new Slot(d*100+p,d,p));
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),true,false,1L);
        return new Snapshot(1,req,new Baselines(saved,saved,saved,saved,null,false,"test"),rules,rules,
                tasks,slots,List.of(),RequirementSet.EMPTY,RequirementSet.EMPTY,new ScheduleSolveOptions(),
                List.of(),List.of(),List.of(),null,null,null,0,null);
    }

    @Test void deterministicConstructionUsesActualSavedPositionsAndLeavesInputIntact() {
        var saved=List.of(place(1,1,1,2),place(2,1,4,2));
        var third=place(3,3,10,1);
        var s=fixture(saved,List.of(third),Set.of(1L,2L));
        var original=new TaskTrials(TABLES,null).build(s);
        String hash=null;
        for(int run=0;run<3;run++) {
            var selection=new SemesterSelection(quality(s),TABLES::score,()->false);
            var seed=selection.start(original,System.nanoTime()+5_000_000_000L);
            assertNotNull(selection.initial());
            TABLES.score(seed);
            var result=verify(s,selection.finish(seed));
            if(hash==null)hash=result.hash();
            assertEquals(hash,result.hash());
            assertEquals(0,result.moved());
            assertEquals(0,result.after().gaps());
            assertEquals(0,result.after().eveningUnits());
            assertEquals(3,result.after().taskCount());
            assertEquals(1,result.inserted());
        }
        assertTrue(original.getLessons().stream().filter(l->!l.isPinned()).allMatch(l->l.getTimeslot()==null));
    }

    @Test void preservesBestValidatedTrialIfLaterCandidateMovesToEvening() {
        var saved=List.of(place(1,1,1,2));
        var third=place(2,3,10,1);
        var s=fixture(saved,List.of(third),Set.of(1L));
        var selection=new SemesterSelection(quality(s),TABLES::score,()->false);
        var initial=selection.start(new TaskTrials(TABLES,null).build(s),System.nanoTime()+5_000_000_000L);
        var late=TABLES.build(s,List.of(saved.get(0),third),Set.of(),Set.of(2L),false);
        var nativeScore=TABLES.score(initial);
        long[] soft=nativeScore.softScores().clone();
        soft[TimetableScorePolicy.QUALITY]+=1000;
        late.setScore(BendableLongScore.of(new long[]{0},soft));
        var chosen=verify(s,selection.finish(late));
        assertEquals(0,chosen.after().eveningUnits());
        assertFalse(new SemesterQuality.Metrics(1,0,0).within(quality(s).measure(initial)));
        assertFalse(new SemesterQuality.Metrics(0,1,0).within(quality(s).measure(initial)));
        assertFalse(new SemesterQuality.Metrics(0,0,1).within(quality(s).measure(initial)));
        assertEquals(chosen.hash(),TABLES.hash(TABLES.placements(initial)));
    }

    private Snapshot campusFixture() {
        var base=fixture(List.of(place(1,1,1,2),place(2,1,3,2)),List.of(place(3,2,1,2)),Set.of(1L,2L));
        var tasks=base.catalog().stream().map(t->new TaskFact(t.courseId(),t.taskId(),t.name(),null,"理论",
                "同一教师",1L,t.courseId()==3?"仓前":"下沙",false,t.defaultSpan(),t.classes(),t.weeks())).toList();
        return new Snapshot(base.version(),base.request(),base.baselines(),base.rules(),base.currentRules(),tasks,
                base.slots(),base.preferences(),base.inheritedRequirements(),base.effectiveRequirements(),base.solveOptions(),
                base.history(),base.issues(),List.of(),null,null,null,0,null);
    }

    @Test void keepsTeacherOnOneCampusWithoutSplittingFixedBlocks() {
        var s=campusFixture();
        var problem=new TaskTrials(TABLES,null).build(s);
        var newBlock=problem.getLessons().stream().filter(l->!l.isPinned()).findFirst().orElseThrow();
        var options=newBlock.getTimeslotRange().stream().filter(t->
                t.getDayOfWeek()==1 && t.getPeriodNumber()==6 || t.getDayOfWeek()==2 && t.getPeriodNumber()==1).toList();
        assertEquals(2,options.size());
        newBlock.setTimeslotRange(options);
        var seed=SemesterPositionSeeder.build(problem,0,Long.MAX_VALUE,()->false);
        assertNotNull(seed);
        assertEquals(0,TABLES.score(seed).softScore(TimetableScorePolicy.TEACHER_CAMPUS));
        assertEquals(2,seed.getLessons().stream().filter(l->!l.isPinned()).findFirst().orElseThrow().getTimeslot().getDayOfWeek());
        assertNull(newBlock.getTimeslot());
        // Cross-campus is a preference. The only legal slot must still be usable.
        newBlock.setTimeslotRange(options.stream().filter(t->t.getDayOfWeek()==1).toList());
        var forced=SemesterPositionSeeder.build(problem,0,Long.MAX_VALUE,()->false);
        assertNotNull(forced);
        assertEquals(-1,TABLES.score(forced).softScore(TimetableScorePolicy.TEACHER_CAMPUS));
        assertEquals(0,TABLES.validate(s,TABLES.placements(forced),Set.of(3L),"试排",1L).moved());
    }

    @Test void higherScoreCannotHideNewCrossCampusTravel() {
        var s=campusFixture();
        var selection=new SemesterSelection(quality(s),TABLES::score,()->false);
        var initial=selection.start(new TaskTrials(TABLES,null).build(s),Long.MAX_VALUE);
        var first=TABLES.score(initial);
        assertEquals(0,first.softScore(TimetableScorePolicy.TEACHER_CAMPUS));
        var other=TABLES.build(s,List.of(place(1,1,1,2),place(2,1,3,2),place(3,1,6,2)),Set.of(),Set.of(3L),false);
        var soft=TABLES.score(other).softScores().clone();
        assertEquals(-1,soft[TimetableScorePolicy.TEACHER_CAMPUS]);
        soft[TimetableScorePolicy.IMPORTED_POSITION]=first.softScore(TimetableScorePolicy.IMPORTED_POSITION)+1;
        other.setScore(BendableLongScore.of(new long[]{0},soft));
        assertTrue(other.getScore().compareTo(first)>0);
        assertEquals(TABLES.hash(TABLES.placements(initial)),verify(s,selection.finish(other)).hash());
    }

    @Test void honoursOverridesAndCancellation() {
        var s=fixture(List.of(place(1,1,1,2)),List.of(place(2,3,10,1)),Set.of());
        var problem=new TaskTrials(TABLES,null).build(s);
        assertTrue(quality(s).eligible(problem));
        assertNull(SemesterPositionSeeder.build(problem,0,System.nanoTime()-1,()->false));
        assertNull(SemesterPositionSeeder.build(problem,0,Long.MAX_VALUE,()->true));
        s.solveOptions().setPreserveImportedPositionFirst(true);
        assertFalse(quality(s).eligible(problem));
        var selection=new SemesterSelection(quality(s),TABLES::score,()->false);
        assertSame(problem,selection.start(problem,Long.MAX_VALUE));
        assertNull(selection.initial());
        s.solveOptions().setPreserveImportedPositionFirst(false);
        s.solveOptions().setAvoidFridayAfternoonEnabled(true);
        assertFalse(quality(s).eligible(problem));
    }

    @Test void impossibleDomainLeavesNativeSearchAvailable() {
        var s=fixture(List.of(place(1,1,1,2)),List.of(place(2,1,1,2)),Set.of(1L));
        var problem=new TaskTrials(TABLES,null).build(s);
        var blocked=problem.getLessons().stream().filter(l->!l.isPinned()).findFirst().orElseThrow();
        blocked.setTimeslotRange(blocked.getTimeslotRange().stream().filter(t->t.getDayOfWeek()==1 && t.getPeriodNumber()==1).toList());
        var selection=new SemesterSelection(quality(s),TABLES::score,()->false);
        assertSame(problem,selection.start(problem,Long.MAX_VALUE));
        assertNull(blocked.getTimeslot());
        assertNull(selection.initial());
    }

    @Test void restoresOneDisplacedBlockWithoutChangingOtherClassesOrDroppingCourses() {
        var s=fixture(List.of(place(1,1,1,2)),List.of(place(2,1,1,2)),Set.of());
        var problem=new TaskTrials(TABLES,null).build(s);
        var pending=problem.getLessons().stream().filter(l->l.getTimeslot()==null).findFirst().orElseThrow();
        pending.setTimeslotRange(pending.getTimeslotRange().stream().filter(t->t.getDayOfWeek()==1 && t.getPeriodNumber()==1).toList());
        var trial=SemesterPositionSeeder.build(problem,0,Long.MAX_VALUE,()->false);
        assertNotNull(trial);
        var result=TABLES.validate(s,TABLES.placements(trial),Set.of(2L),"试排",1L);
        assertEquals(1,result.moved());
        assertEquals(2,result.after().taskCount());
        assertEquals(0,ScheduleOverlapDetails.measure(trial.getLessons()).unresolvedUnits());
    }

    private record Checked(Candidate candidate,int fixed) {}
    private Checked run(Snapshot s,List<PlacementDTO> positions,boolean stop) {
        var original=TABLES.validate(s,positions,s.request().requestedCourseIds(),"试排",1);
        var movable=new HashSet<>(OptimizationTimetable.positions(positions).keySet());
        movable.removeAll(s.request().lockedCourseIds());
        var solution=TABLES.build(s,positions,Set.of(),movable,true);
        var result=SemesterGapRepair.run(quality(s),solution,System.nanoTime()+5_000_000_000L,()->stop);
        assertEquals(original.hash(),TABLES.hash(TABLES.placements(solution)));
        var candidate=verify(s,result.solution());
        assertTrue(candidate.after().gaps()<=original.after().gaps());
        assertTrue(candidate.moved()<=original.moved());
        assertTrue(candidate.after().eveningUnits()<=original.after().eveningUnits());
        assertEquals(original.after().totalUnits(),candidate.after().totalUnits());
        assertEquals(original.includedCourseIds(),candidate.includedCourseIds());
        assertEquals(candidate.score(),TABLES.validate(s,candidate.placements(),candidate.includedCourseIds(),"复核",1).score());
        assertTrue(SemesterGapRepair.preservesLevels(BendableLongScore.parseScore(candidate.score()),
                BendableLongScore.parseScore(original.score())));
        return new Checked(candidate,result.fixed());
    }
    @Test void higherTotalCannotMaskRegressionInAnyLaterTier() {
        var baseline=BendableLongScore.of(new long[]{0},new long[]{-2,-4,0});
        var worse=BendableLongScore.of(new long[]{0},new long[]{-1,-3,-1});
        assertTrue(worse.compareTo(baseline)>0);
        assertFalse(SemesterGapRepair.preservesLevels(worse,baseline));
        assertFalse(SemesterGapRepair.preservesLevels(BendableLongScore.of(new long[]{-1},new long[]{0,0,0}),baseline));
        assertTrue(SemesterGapRepair.preservesLevels(baseline,baseline));
    }
    @Test void fillsSinglePeriodBetweenLockedBlocksWithoutMovingThem() {
        var saved=List.of(place(1,1,1,2),place(2,1,4,2),place(4,3,1,4));
        var third=place(3,3,10,1);
        var result=run(fixture(saved,List.of(third),Set.of(1L,2L,4L)),List.of(saved.get(0),saved.get(1),saved.get(2),third),false);
        assertEquals(0,result.fixed());
        assertEquals(0,result.candidate().after().gaps());
        assertEquals(0,result.candidate().after().eveningUnits());
        assertEquals(3,OptimizationTimetable.positions(result.candidate().placements()).get(3L).getStartUnit());
    }
    @Test void keepsGapIfFillingItWouldDegradeNativeLoadQuality() {
        var saved=List.of(place(1,1,1,2),place(2,1,4,2));
        var third=place(3,3,10,1);
        var result=run(fixture(saved,List.of(third),Set.of(1L,2L)),List.of(saved.get(0),saved.get(1),third),false);
        assertEquals(0,result.fixed());
        assertEquals(1,result.candidate().after().gaps());
    }
    @Test void fixedGapCannotBeHiddenByOverlapOrShortening() {
        var saved=List.of(place(1,1,1,2),place(2,1,4,2));
        var third=place(3,2,1,2);
        var result=run(fixture(saved,List.of(third),Set.of(1L,2L)),List.of(saved.get(0),saved.get(1),third),false);
        assertEquals(1,result.fixed());
        assertEquals(1,result.candidate().after().gaps());
        assertEquals(0,result.candidate().moved());
    }
    @Test void noGapAcrossLunchOrDays() {
        var saved=List.of(place(1,1,1,2),place(2,1,8,2),place(3,2,4,2));
        var result=run(fixture(saved,List.of(),Set.of(1L,2L,3L)),saved,false);
        assertEquals(0,result.fixed());
        assertEquals(0,result.candidate().after().gaps());
    }
    @Test void returnsSavedCourseAndRehomesOneDisplacedPendingBlock() {
        var saved=List.of(place(1,1,1,2));
        var pending=place(2,1,1,2);
        var positions=List.of(place(1,2,1,2),pending);
        var s=fixture(saved,List.of(pending),Set.of());
        assertEquals(1,run(s,positions,true).candidate().moved());
        var result=run(s,positions,false);
        assertEquals(0,result.candidate().moved());
        assertEquals(2,result.candidate().after().taskCount());
    }
    @Test void neverIntroducesGapWhileReturningSavedCourse() {
        var saved=List.of(place(1,1,1,2),place(2,1,4,2));
        var positions=List.of(place(1,2,1,2),saved.get(1));
        var result=run(fixture(saved,List.of(),Set.of(2L)),positions,false);
        assertEquals(1,result.candidate().moved());
        assertEquals(0,result.candidate().after().gaps());
    }
}
