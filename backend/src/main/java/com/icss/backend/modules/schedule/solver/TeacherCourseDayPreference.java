package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.util.*;

/** Count each teacher/day pair once, independently of class counts and lesson lengths. */
public final class TeacherCourseDayPreference {
    public static final String CONSTRAINT = "Prefer teacher different courses on adjacent days";
    public static final int VERSION = 2;

    private TeacherCourseDayPreference() { }

    public record Metric(Long teacherId, String teacherName, Map<Integer, Set<String>> coursesByDay,
            int penaltyUnits) { }

    private static Map<Integer, Set<String>> coursesByDay(List<Lesson> lessons) {
        Map<Integer, Set<String>> days = new TreeMap<>();
        for (Lesson lesson : lessons) {
            if (lesson.getTeacherId() == null || lesson.getTimeslot() == null) continue;
            String course = TimetableConstraintProvider.lessonCourseName(lesson);
            Integer day = lesson.getTimeslot().getDayOfWeek();
            if (course == null || course.isBlank() || day == null || day < 1 || day > 7) continue;
            days.computeIfAbsent(day, ignored -> new TreeSet<>()).add(course);
        }
        return days;
    }

    public static int penaltyUnits(List<Lesson> lessons) {
        String[] first=new String[8];boolean[] mixed=new boolean[8];
        for(var lesson:lessons) {
            if(lesson.getTeacherId()==null || lesson.getTimeslot()==null)continue;
            Integer day=lesson.getTimeslot().getDayOfWeek();
            if(day==null || day<1 || day>7)continue;
            String course=TimetableConstraintProvider.lessonCourseName(lesson);
            if(course==null || course.isBlank())continue;
            if(first[day]==null)first[day]=course;
            else if(!first[day].equals(course))mixed[day]=true;
        }
        int units=0;
        for(int a=1;a<=7;a++)if(first[a]!=null)for(int b=a+2;b<=7;b++)if(first[b]!=null) {
            if(!mixed[a] && !mixed[b] && first[a].equals(first[b]))continue;
            units+=b-a-1;
        }
        return units;
    }

    private static int penaltyUnits(Map<Integer, Set<String>> days) {
        var entries = new ArrayList<>(days.entrySet());
        int units = 0;
        for (int first = 0; first < entries.size(); first++) {
            for (int second = first + 1; second < entries.size(); second++) {
                var left = entries.get(first);
                var right = entries.get(second);
                // Only two singleton sets containing the same course have no cross-course pair.
                if (left.getValue().size() == 1 && right.getValue().size() == 1
                        && left.getValue().equals(right.getValue())) continue;
                units += Math.max(0, right.getKey() - left.getKey() - 1);
            }
        }
        return units;
    }

    public static List<Metric> measure(TimetableSolution solution) {
        Map<Long, List<Lesson>> teachers = new TreeMap<>();
        solution.getLessons().stream().flatMap(l -> TheoryLabLessonSupport.scoringParts(l).stream())
                .filter(l -> l.getTeacherId() != null && l.getTimeslot() != null)
                .forEach(l -> teachers.computeIfAbsent(l.getTeacherId(), ignored -> new ArrayList<>()).add(l));
        List<Metric> result = new ArrayList<>();
        teachers.forEach((teacher, lessons) -> {
            var days = coursesByDay(lessons);
            if (days.values().stream().flatMap(Set::stream).distinct().count() < 2) return;
            String name = lessons.stream().map(Lesson::getTeachingTask).filter(Objects::nonNull)
                    .map(t -> t.getTeacher()).filter(Objects::nonNull).map(t -> t.getName())
                    .filter(Objects::nonNull).findFirst().orElse(teacher.toString());
            result.add(new Metric(teacher, name, days, penaltyUnits(days)));
        });
        return List.copyOf(result);
    }
}
