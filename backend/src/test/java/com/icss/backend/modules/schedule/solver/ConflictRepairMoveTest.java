package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.director.ScoreDirector;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.icss.backend.modules.schedule.solver.GapAndUnboundPairTest.*;

class ConflictRepairMoveTest {
    @Test void directedChainCanFreeAConflictByDisplacingTwoOtherBlocksAndUndoExactly() {
        var p=TimetableBoundaryRegressionTest.problem(8,4,4,true,false,2,2,2,2);
        place(p,0,1,1);place(p,1,1,1);place(p,2,1,3);place(p,3,1,5);p.getLessons().get(1).setPinned(true);
        for(int i:new int[]{0,2,3}) {
            int start=i==0?1:i==2?3:5;
            p.getLessons().get(i).setTimeslotRange(p.getTimeslots().stream().filter(s->s.getDayOfWeek()==1 && (s.getPeriodNumber()==start || s.getPeriodNumber()==start+2)).toList());
        }
        var initial=SCORES.updateScore(p);var moves=new ConflictRepairMoveFactory().createMoveList(p);
        var move=moves.stream().filter(m->m.getPlanningEntities().size()==3).findFirst().orElseThrow();
        @SuppressWarnings("unchecked") var director=(ScoreDirector<TimetableSolution>)mock(ScoreDirector.class);
        assertTrue(move.isMoveDoable(director));var undo=move.createUndoMove(director);move.doMoveOnGenuineVariables(director);
        assertEquals(0,SCORES.updateScore(p).hardScore(0));assertEquals(0,p.getScore().softScore(TimetableScorePolicy.OVERLAP));
        assertEquals(1,p.getLessons().get(1).getTimeslot().getPeriodNumber());undo.doMoveOnGenuineVariables(director);assertEquals(initial,SCORES.updateScore(p));
    }
    @Test void noConflictsAndFullyPinnedConflictsProduceNoDirectedMoves() {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,true,false,2,2);place(p,0,1,1);place(p,1,2,1);
        assertTrue(new ConflictRepairMoveFactory().createMoveList(p).isEmpty());place(p,1,1,1);p.getLessons().forEach(l->l.setPinned(true));
        assertTrue(new ConflictRepairMoveFactory().createMoveList(p).isEmpty());
    }
}
