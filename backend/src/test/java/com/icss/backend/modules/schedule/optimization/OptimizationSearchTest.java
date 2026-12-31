package com.icss.backend.modules.schedule.optimization;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.solver.*;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.solver.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.util.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import static org.junit.jupiter.api.Assertions.*;

class OptimizationSearchTest {
    @ParameterizedTest @ValueSource(ints={30,120,360})
    void scopedBalanceImprovesUnderSharedBudgetAcrossScales(int size)throws Exception {
        exercise(size,5000L,true);
    }
    @ParameterizedTest @ValueSource(ints={30,120,360})
    void shortSharedBudgetReturnsValidatedCandidatesOrAnExplicitLimitedSearchConclusion(int size)throws Exception {
        exercise(size,1000L,false);
    }
    private void exercise(int size,long budget,boolean requireImprovement)throws Exception {
        var helper=new OptimizationTimetableTest();helper.hash();List<TaskFact> tasks=new ArrayList<>();List<PlacementDTO> placements=new ArrayList<>();
        for(int i=0;i<size;i++){String name=i<6?"甲":"班"+(i/6);tasks.add(new TaskFact(i+1,null,"课程"+i,null,null,"教师"+i,(long)i+1,"本部",false,1,Map.of(name,(long)i/6+1),"1-16"));placements.add(OptimizationTimetableTest.p(i+1,name,1,i%6+1,1));}
        var original=OptimizationTimetableTest.snapshot(tasks,placements,Set.of(),Set.of(),false,RequirementSet.EMPTY);
        var req=new Prepare("scale",UUID.randomUUID().toString(),"OPT-TEST",Mode.BALANCE,"甲",Set.of(),Set.of(),true,12,budget,"",null);
        var goal=new RequirementRule("balance",RequirementRule.Kind.DAILY_BALANCE,RequirementRule.Direction.PREFER,RequirementRule.Priority.SPECIAL,RequirementRule.Strength.NORMAL,"CLASS_NAME:甲",Set.of(1L,2L,3L,4L,5L,6L),Set.of(),Set.of(),0,20,List.of("均衡甲班"),"USER_REQUEST",null,"");
        var facts=new RequirementSet(List.of(goal),Map.of());var snapshot=new Snapshot(1,req,original.baselines(),original.rules(),original.currentRules(),tasks,original.slots(),List.of(),RequirementSet.EMPTY,facts,original.solveOptions(),List.of(),List.of(),List.of(),null,null,null,0,null);
        var results=new ArrayList<Map<String,Object>>();
        for(long seed:List.of(20260519L,20260520L)) {
            var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed));
            try(var manager=SolverManager.<TimetableSolution,Long>create(factory)) {
                var table=new OptimizationTimetable(ScoreManager.create(factory),helper.hashes);var search=new OptimizationSearchService(table,new PrioritizedTimetableSolver(manager,ScoreManager.create(factory)));
                var result=search.search(snapshot,1L,UUID.randomUUID().toString(),()->false);
                if(requireImprovement)assertFalse(result.candidates().isEmpty(),result.conclusion());
                else if(result.candidates().isEmpty())assertTrue(result.conclusion().contains("限时内未找到") && result.conclusion().contains("不代表全局无解"),result.conclusion());
                assertTrue(result.elapsedMillis()<budget+5000,"shared budget plus bounded validation overhead exceeded limit");
                for(var candidate:result.candidates()){assertEquals(size,candidate.after().taskCount());assertTrue(candidate.after().balance()<candidate.before().balance());assertTrue(candidate.moved()<=12);table.validate(snapshot,candidate.placements(),Set.of(),"verified",1L);}
                var row=new LinkedHashMap<String,Object>();row.putAll(Map.of("size",size,"seed",seed,"budgetMillis",budget,"elapsedMillis",result.elapsedMillis(),"candidateCount",result.candidates().size(),"conclusion",result.conclusion(),"improvementRequired",requireImprovement));
                if(!result.candidates().isEmpty()){row.put("balanceBefore",result.candidates().get(0).before().balance());row.put("balanceAfter",result.candidates().get(0).after().balance());}results.add(row);
            }
        }
        var report=Path.of(System.getProperty("icss.optimization.calibration.output","target/surefire-reports/optimization-calibration"));Files.createDirectories(report);Files.writeString(report.resolve("size-"+size+"-budget-"+budget+".json"),new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(results));
    }
    @Test void cancellationBeforeComputationCannotProduceCandidate()throws Exception {
        var helper=new OptimizationTimetableTest();helper.hash();var s=OptimizationTimetableTest.snapshot(List.of(OptimizationTimetableTest.task(1,"甲",1,2)),List.of(OptimizationTimetableTest.p(1,"甲",1,1,2)),Set.of(),Set.of(),false,RequirementSet.EMPTY);
        var solver=org.mockito.Mockito.mock(PrioritizedTimetableSolver.class);var search=new OptimizationSearchService(helper.timetable,solver);var result=search.search(s,1L,"cancelled",()->true);assertTrue(result.candidates().isEmpty());org.mockito.Mockito.verifyNoInteractions(solver);
    }
}
