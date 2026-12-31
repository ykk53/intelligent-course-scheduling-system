package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnboundTheoryLabSeederTest {
    @Test void construction_shouldRestoreIndependentEntitiesAndTheirCompleteRanges() {
        var p=GapAndUnboundPairTest.pair(5,4,3,false,2,2);
        p.getLessons().get(0).setClassLoadPriority(32);p.getLessons().get(1).setClassLoadPriority(40);
        var before=p.getLessons().stream().map(Lesson::getTimeslot).toList();
        var result=new UnboundTheoryLabSeeder().seed(p,Duration.ofSeconds(1));
        assertNotNull(result);assertEquals(2,result.getLessons().size());
        for(int i=0;i<2;i++) {
            assertNull(result.getLessons().get(i).getBoundLab());
            assertEquals(2,result.getLessons().get(i).getSpanUnits());
            assertEquals(p.getLessons().get(i).getTimeslotRange(),result.getLessons().get(i).getTimeslotRange());
            assertEquals(p.getLessons().get(i).getClassLoadPriority(),result.getLessons().get(i).getClassLoadPriority());
            assertFalse(result.getLessons().get(i).getTeachingTask().getCourse().isTheoryLabBound());
        }
        assertEquals(before,p.getLessons().stream().map(Lesson::getTimeslot).toList());
        assertEquals(0,GapAndUnboundPairTest.SCORES.updateScore(result).hardScore(0));
        assertEquals(1,result.getScore().softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
    }

    @Test void groupingFailure_shouldFallBackWithoutChangingTheOriginalInput() {
        var p=GapAndUnboundPairTest.pair(4,4,4,false,2,2);
        for(var l:p.getLessons()) l.setTimeslotRange(List.of(GapAndUnboundPairTest.slot(p,1,1),GapAndUnboundPairTest.slot(p,1,3)));
        // Zero budget exercises the bounded fallback without altering source assignments or ranges.
        assertNull(new UnboundTheoryLabSeeder().seed(p,Duration.ZERO));
        assertEquals(List.of(1,3),p.getLessons().stream().map(l->l.getTimeslot().getPeriodNumber()).toList());
        assertTrue(p.getLessons().stream().allMatch(l->l.getBoundLab()==null));
    }

    @Test void oneFixedPartner_shouldRemainAnOrdinaryIndependentProblem() {
        var p=GapAndUnboundPairTest.pair(4,4,4,false,2,2);
        p.getLessons().get(0).setPinned(true);
        assertNull(new UnboundTheoryLabSeeder().seed(p,Duration.ofSeconds(1)));
        assertTrue(p.getLessons().get(0).isPinned());assertNull(p.getLessons().get(1).getBoundLab());
    }

    @Test void pairTooLongForEveryPart_shouldRemainSeparate() {
        var p=GapAndUnboundPairTest.pair(5,4,3,false,4,2);
        assertNull(new UnboundTheoryLabSeeder().seed(p,Duration.ofSeconds(1)));
        assertEquals(2,p.getLessons().size());assertEquals(4,p.getLessons().get(0).getSpanUnits());
    }
}

