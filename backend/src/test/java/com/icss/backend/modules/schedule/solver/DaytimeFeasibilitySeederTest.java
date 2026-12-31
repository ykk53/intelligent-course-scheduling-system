package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.TeacherPreference;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DaytimeFeasibilitySeederTest {
    @Test void seed_shouldFitExactCapacityAndKeepMergedClassAndTeacherResourcesSeparate() {
        var source=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,4,4,4,4,4,4,4,4,4,4);
        source.getLessons().forEach(l->{l.setClassGroupIds("1,2,2");l.setTimeslotRange(l.getTimeslotRange().stream().filter(s->s.getPeriodNumber()<=5).toList());});
        assertTrue(new DaytimeFeasibilitySeeder().seed(source,Duration.ofSeconds(2)));
        var used=new HashSet<String>();
        for(var lesson:source.getLessons()) for(int p=lesson.getTimeslot().getPeriodNumber();p<=lesson.getEndPeriod();p++)
            assertTrue(used.add(lesson.getTimeslot().getDayOfWeek()+":"+p));
        assertEquals(40,used.size());
    }
    @Test void existingOverlappingPins_shouldStayFixedWithoutAddingNewOverlap() {
        var source=TimetableBoundaryRegressionTest.problem(4,4,4,true,false,2,2,2,2);
        source.getLessons().subList(0,2).forEach(l->{l.setTimeslot(source.getTimeslots().get(0));l.setPinned(true);});
        assertTrue(new DaytimeFeasibilitySeeder().seed(source,Duration.ofSeconds(1)));
        assertEquals(source.getLessons().get(0).getTimeslot(),source.getLessons().get(1).getTimeslot());
        for(var l:source.getLessons().subList(2,4)) assertFalse(l.getTimeslot().getDayOfWeek()==1 && l.getTimeslot().getPeriodNumber()<=2);
    }
    @Test void forbiddenSpanIntersection_shouldExcludeEvenPartiallyForbiddenCandidates() {
        var source=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,4);
        var lesson=source.getLessons().get(0);
        lesson.setTimeslotRange(lesson.getTimeslotRange().stream().filter(s->s.getDayOfWeek()==1 && s.getPeriodNumber()<9).toList());
        var p=new TeacherPreference();p.setTeacher(source.getTeachers().get(0));p.setPreferenceLevel(-1);p.setDayOfWeek(1);p.setPeriodLabel(" 2 - 6 ");
        source.setTeacherPreferences(List.of(p));assertFalse(new DaytimeFeasibilitySeeder().seed(source,Duration.ofSeconds(1)));assertNull(lesson.getTimeslot());
    }
    @Test void timeoutOrFailure_shouldRestorePreviousAssignments() {
        var source=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,4,4);
        var slot=source.getTimeslots().get(0);source.getLessons().forEach(l->{l.setTimeslotRange(List.of(slot));l.setTimeslot(slot);});
        assertFalse(new DaytimeFeasibilitySeeder().seed(source,Duration.ofSeconds(1)));source.getLessons().forEach(l->assertSame(slot,l.getTimeslot()));
        assertFalse(new DaytimeFeasibilitySeeder().seed(source,Duration.ZERO));source.getLessons().forEach(l->assertSame(slot,l.getTimeslot()));
    }
    @Test void capacityBound_shouldNeverRejectRandomKnownFeasibleSparseCandidates() {
        Random random=new Random(20261024);
        for(int iteration=0;iteration<200;iteration++) {
            var source=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2,2,2,2);
            var witness=new ArrayList<>(source.getTimeslots().stream().filter(s->s.getPeriodNumber()==1 || s.getPeriodNumber()==5).toList());
            Collections.shuffle(witness,random);
            for(int i=0;i<6;i++) {
                var lesson=source.getLessons().get(i);var chosen=witness.get(i);
                lesson.setTimeslotRange(lesson.getTimeslotRange().stream().filter(s->s==chosen || random.nextInt(4)==0 && s.getPeriodNumber()<8).toList());
                if(random.nextBoolean()) {lesson.setPinned(true);lesson.setTimeslot(chosen);}
            }
            assertTrue(DaytimeCapacityBound.canFit(source.getLessons()));
            assertTrue(new DaytimeFeasibilitySeeder().seed(source,Duration.ofSeconds(1)));
        }
    }
}
