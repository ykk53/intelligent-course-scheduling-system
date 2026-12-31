package com.icss.backend.modules.schedule.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import java.util.stream.Collectors;

/** Search bound lessons as an indivisible interval; retain their individual tasks at the boundary. */
public final class TheoryLabLessonSupport {
    private TheoryLabLessonSupport() { }

    public static List<Lesson> combine(List<Lesson> lessons) {
        return combine(lessons, Set.of());
    }

    /** Already scheduled pairs retain independent manual positions when unlocked. */
    public static List<Lesson> combine(List<Lesson> lessons, Set<Long> alreadyScheduled) {
        Map<Long, Lesson> byCourse = lessons.stream().collect(Collectors.toMap(
                l -> l.getTeachingTask().getCourse().getId(), l -> l));
        Set<Long> labs = new HashSet<>();
        if (!lessons.isEmpty()) {
            validate(lessons, lessons.get(0).getScheduleRules(), alreadyScheduled.isEmpty());
        }
        for (var pair : TheoryLabBindingSupport.pairs(byCourse.values().stream().map(l -> l.getTeachingTask().getCourse()).toList())) {
            if (!pair.bound(lessons.get(0).getScheduleRules()) || alreadyScheduled.contains(pair.theory().getId()) && alreadyScheduled.contains(pair.lab().getId())) continue;
            Lesson theory = byCourse.get(pair.theory().getId()), lab = byCourse.get(pair.lab().getId());
            if (theory.isPinned() != lab.isPinned()) throw new BusinessException(4002, "绑定课程的理论和实验必须一起固定");
            // Saved manual positions are immutable, including deliberately separated pairs.
            if (theory.isPinned()) continue;
            theory.setBoundLab(LessonGenerator.copyOf(lab));
            theory.setSpanUnits(theory.getSpanUnits() + lab.getSpanUnits());
            labs.add(pair.lab().getId());
        }
        return lessons.stream().filter(l -> !labs.contains(l.getTeachingTask().getCourse().getId())).collect(Collectors.toCollection(ArrayList::new));
    }

    public static boolean legalStart(Lesson lesson, Timeslot start, List<Timeslot> slots, ScheduleRules rules) {
        if (!rules.isLegalStart(start.getPeriodNumber(), lesson.getSpanUnits())) return false;
        if (lesson.getBoundLab() == null) return true;
        int theoryUnits = lesson.getSpanUnits() - lesson.getBoundLab().getSpanUnits();
        return TheoryLabBindingSupport.legalStart(rules, start.getPeriodNumber(), lesson.getSpanUnits())
                && slots.stream().anyMatch(s -> Objects.equals(s.getDayOfWeek(), start.getDayOfWeek())
                        && s.getPeriodNumber() == start.getPeriodNumber() + theoryUnits);
    }

    public static List<Lesson> expand(List<Lesson> blocks, List<Timeslot> slots) {
        List<Lesson> result = new ArrayList<>();
        for (Lesson block : blocks) {
            Lesson theory = LessonGenerator.copyOf(block);
            Lesson lab = theory.getBoundLab(); theory.setBoundLab(null);
            if (lab == null) { result.add(theory); continue; }
            theory.setSpanUnits(theory.getSpanUnits() - lab.getSpanUnits());
            if (theory.getTimeslot() != null) {
                lab.setTimeslot(slots.stream().filter(s -> Objects.equals(s.getDayOfWeek(), theory.getTimeslot().getDayOfWeek())
                        && s.getPeriodNumber() == theory.getTimeslot().getPeriodNumber() + theory.getSpanUnits())
                        .findFirst().orElseThrow(() -> new BusinessException(4002, "绑定实验课对应的真实时间槽不存在")));
            } else lab.setTimeslot(null);
            lab.setScheduleRules(theory.getScheduleRules());
            result.add(theory); result.add(lab);
        }
        return result;
    }

    public static List<Lesson> scoringParts(Lesson block) {
        if (block.getBoundLab() == null) return List.of(block);
        Lesson theory = LessonGenerator.copyOf(block);
        Lesson lab = theory.getBoundLab(); theory.setBoundLab(null);
        theory.setSpanUnits(theory.getSpanUnits() - lab.getSpanUnits());
        Timeslot start = new Timeslot();
        start.setDayOfWeek(block.getTimeslot().getDayOfWeek());
        start.setPeriodNumber(block.getTimeslot().getPeriodNumber() + theory.getSpanUnits());
        lab.setTimeslot(start); lab.setScheduleRules(block.getScheduleRules());
        lab.setSameCourseSameDayEnabled(block.isSameCourseSameDayEnabled());
        lab.setPreferConsecutiveLessonsEnabled(block.isPreferConsecutiveLessonsEnabled());
        lab.setAvoidFridayAfternoonEnabled(block.isAvoidFridayAfternoonEnabled());
        lab.setMatchHistoricalTimetableEnabled(block.isMatchHistoricalTimetableEnabled());
        return List.of(theory, lab);
    }

    public static void validate(List<Lesson> lessons, ScheduleRules rules) {
        validate(lessons, rules, true);
    }

    public static void validate(List<Lesson> lessons, ScheduleRules rules, boolean requireTogether) {
        List<Course> courses = lessons.stream().map(l -> l.getTeachingTask().getCourse()).distinct().toList();
        List<PlacementDTO> placements = lessons.stream().filter(l -> l.getTimeslot() != null).map(l -> {
            PlacementDTO p = new PlacementDTO(); p.setCourseId(l.getTeachingTask().getCourse().getId());
            p.setDay(String.valueOf(l.getTimeslot().getDayOfWeek())); p.setStartUnit(l.getTimeslot().getPeriodNumber());
            p.setSpan(l.getSpanUnits()); return p;
        }).toList();
        TheoryLabBindingSupport.validatePlacements(placements, courses, rules, false);
        if (requireTogether) {
            for (var pair : TheoryLabBindingSupport.pairs(courses)) {
                if (!pair.differentDay(rules)) continue;
                var theory = placements.stream().filter(p -> p.getCourseId().equals(pair.theory().getId())).findFirst();
                var lab = placements.stream().filter(p -> p.getCourseId().equals(pair.lab().getId())).findFirst();
                if (theory.isPresent() && lab.isPresent() && Objects.equals(theory.get().getDay(), lab.get().getDay()))
                    throw new BusinessException(4002, "课程“" + pair.theory().getCourseName() + "”已设置理论和实验不排在同天");
            }
            for (var pair : TheoryLabBindingSupport.pairs(courses)) {
                if (!pair.bound(rules)) continue;
                Lesson theory = lessons.stream().filter(l -> l.getTeachingTask().getCourse().getId().equals(pair.theory().getId())).findFirst().orElseThrow();
                Lesson lab = lessons.stream().filter(l -> l.getTeachingTask().getCourse().getId().equals(pair.lab().getId())).findFirst().orElseThrow();
                if (theory.isPinned() != lab.isPinned()) throw new BusinessException(4002, "绑定课程的理论和实验必须一起固定");
            }
            TheoryLabBindingSupport.validatePlacements(placements, lessons.stream().filter(l -> !l.isPinned())
                    .map(l -> l.getTeachingTask().getCourse()).distinct().toList(), rules);
        }
    }

    public static List<Lesson> relocate(List<Lesson> lessons, Long lessonId, Timeslot target,
            List<Timeslot> slots, ScheduleRules rules) {
        Lesson source = lessons.stream().filter(l -> l.getId().equals(lessonId)).findFirst()
                .orElseThrow(() -> new BusinessException(4004, "课节不存在"));
        if (!rules.isLegalStart(target.getPeriodNumber(), source.getSpanUnits())) {
            throw new BusinessException(4002, "课程超出有效节次范围或不允许跨时间段");
        }
        List<Lesson> result = new ArrayList<>();
        for (Lesson old : lessons) {
            if (!old.getId().equals(lessonId)) {
                result.add(old); continue;
            }
            Lesson copy = LessonGenerator.copyOf(old);
            copy.setTimeslot(slots.stream().filter(s -> Objects.equals(s.getDayOfWeek(), target.getDayOfWeek()) && s.getPeriodNumber().equals(target.getPeriodNumber()))
                    .findFirst().orElseThrow(() -> new BusinessException(4002, "绑定课程超出有效节次范围")));
            result.add(copy);
        }
        validate(result, rules, false);
        return result;
    }
}
