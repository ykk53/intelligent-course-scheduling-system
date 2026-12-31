package com.icss.backend.modules.schedule.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.dto.AlternativeSlotDTO;
import com.icss.backend.modules.schedule.dto.AlternativeSlotsResult;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.TeacherPreferenceRepository;
import com.icss.backend.modules.schedule.repository.TimeslotRepository;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AlternativeSlotService {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final Pattern PERIOD_RANGE = Pattern.compile("^(\\d{1,2})(?:\\s*-\\s*(\\d{1,2}))?$");

    private final LessonRepository lessonRepository;
    private final TimeslotRepository timeslotRepository;
    private final TeacherPreferenceRepository teacherPreferenceRepository;
    private final ScheduleRuleService ruleService;
    private final ScheduleSolverService scheduleSolverService;

    public AlternativeSlotService(
            LessonRepository lessonRepository,
            TimeslotRepository timeslotRepository,
            TeacherPreferenceRepository teacherPreferenceRepository,
            ScheduleRuleService ruleService,
            ScheduleSolverService scheduleSolverService
    ) {
        this.lessonRepository = lessonRepository;
        this.timeslotRepository = timeslotRepository;
        this.teacherPreferenceRepository = teacherPreferenceRepository;
        this.ruleService = ruleService;
        this.scheduleSolverService = scheduleSolverService;
    }

    @Transactional(readOnly = true)
    public AlternativeSlotsResult evaluateAlternatives(
            Long lessonId,
            Integer targetDay,
            Integer targetPeriod,
            int limit,
            boolean avoidFridayAfternoon
    ) {
        if (lessonId == null) {
            throw new BusinessException(4002, "lessonId is required");
        }
        AlternativeSlotsResult result = new AlternativeSlotsResult();
        if (targetDay != null && targetPeriod != null) {
            Timeslot target = timeslotRepository
                    .findByDayOfWeekAndPeriodNumber(targetDay, targetPeriod)
                    .orElse(null);
            if (target != null) {
                SwapCheckResult check = scheduleSolverService.checkSwap(lessonId, target.getId());
                result.setTargetValid(check.isValid());
                result.setViolations(check.getViolations().stream()
                        .map(this::localizeViolation)
                        .toList());
                if (check.isValid()) {
                    result.setMessage("目标时段可用，不需要备选时段");
                    return result;
                }
            }
        }
        List<AlternativeSlotDTO> alternatives = findAlternatives(
                lessonId, targetDay, targetPeriod, limit, avoidFridayAfternoon
        );
        result.setAlternatives(alternatives);
        if (alternatives.isEmpty()) {
            result.setMessage("没有找到可用的备选时段");
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<AlternativeSlotDTO> findAlternatives(
            Long lessonId,
            Integer preferredDay,
            Integer preferredPeriod,
            int limit,
            boolean avoidFridayAfternoon
    ) {
        return findAlternatives(lessonId,preferredDay,preferredPeriod,limit,avoidFridayAfternoon,"");
    }

    /** Filter the entire native candidate set before ranking and bounded feasibility checks. */
    @Transactional(readOnly = true)
    public List<AlternativeSlotDTO> findAlternatives(Long lessonId,Integer preferredDay,Integer preferredPeriod,
            int limit,boolean avoidFridayAfternoon,String requiredPart) {
        if(!Set.of("","上午","下午","晚上","白天").contains(requiredPart))throw new BusinessException(4001,"时段筛选无效");
        if (lessonId == null) {
            throw new BusinessException(4002, "lessonId is required");
        }
        int safeLimit = Math.max(1, Math.min(5, limit));
        Lesson target = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new BusinessException(4004, "lesson not found"));
        if (target.getTeachingTask() == null || target.getTeachingTask().getSemester() == null) {
            return List.of();
        }
        Long semesterId = target.getTeachingTask().getSemester().getId();
        ScheduleRules rules = ruleService.getLessonRules(semesterId);
        List<Lesson> allLessons = lessonRepository.findAssignedBySemesterId(semesterId);
        Lesson targetLesson = allLessons.stream()
                .filter(lesson -> lesson.getId().equals(lessonId))
                .findFirst()
                .orElse(target);
        if (targetLesson.getTimeslot() == null) {
            return List.of();
        }

        List<Timeslot> timeslots = timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
        List<Lesson> attachLessons = new ArrayList<>(allLessons);
        if (attachLessons.stream().noneMatch(lesson -> lesson.getId().equals(lessonId))) {
            attachLessons.add(targetLesson);
        }
        ScheduleRuleSupport.attach(attachLessons, timeslots, rules);

        int span = targetLesson.getSpanUnits() == null ? 1 : targetLesson.getSpanUnits();
        Long teacherId = teacherIdOf(targetLesson);
        boolean hardClass = !Boolean.TRUE.equals(rules.allowCourseOverlap());

        Map<Long, Set<Integer>> teacherBusy = new HashMap<>();
        Map<Long, Set<Integer>> classBusy = new HashMap<>();
        for (Lesson lesson : allLessons) {
            if (lesson.getId().equals(lessonId) || lesson.getTimeslot() == null) {
                continue;
            }
            int start = lesson.getTimeslot().getPeriodNumber();
            int otherSpan = lesson.getSpanUnits() == null ? 1 : lesson.getSpanUnits();
            Long otherTeacher = teacherIdOf(lesson);
            for (int period = start; period < start + otherSpan; period += 1) {
                int key = key(lesson.getTimeslot().getDayOfWeek(), period);
                if (otherTeacher != null) {
                    teacherBusy.computeIfAbsent(otherTeacher, ignored -> new HashSet<>()).add(key);
                }
                if (hardClass) {
                    for (Long classGroupId : lesson.getClassGroupIdSet()) {
                        classBusy.computeIfAbsent(classGroupId, ignored -> new HashSet<>()).add(key);
                    }
                }
            }
        }

        Set<Integer> forbidden = new HashSet<>();
        if (teacherId != null) {
            for (TeacherPreference preference : teacherPreferenceRepository.findBySemesterId(semesterId)) {
                if (preference.getTeacher() == null
                        || !teacherId.equals(preference.getTeacher().getId())
                        || preference.getPreferenceLevel() == null
                        || preference.getPreferenceLevel() >= 0
                        || preference.getDayOfWeek() == null) {
                    continue;
                }
                int[] range = parsePeriodRange(preference.getPeriodLabel());
                if (range == null) {
                    continue;
                }
                for (int period = range[0]; period <= range[1]; period += 1) {
                    forbidden.add(key(preference.getDayOfWeek(), period));
                }
            }
        }

        int originalDay = targetLesson.getTimeslot().getDayOfWeek();
        List<Candidate> candidates = new ArrayList<>();
        for (Timeslot slot : targetLesson.getTimeslotRange()) {
            if (slot.getId().equals(targetLesson.getTimeslot().getId())) {
                continue;
            }
            int day = slot.getDayOfWeek();
            int start = slot.getPeriodNumber();
            int requiredPartIndex=switch(requiredPart){case "上午"->0;case "下午"->1;case "晚上"->2;default->-1;};
            if(requiredPart.equals("白天") && (rules.partOf(start)>=2 || rules.partOf(start+span-1)>=2))continue;
            if(requiredPartIndex>=0 && (rules.partOf(start)!=requiredPartIndex || rules.partOf(start+span-1)!=requiredPartIndex))continue;
            boolean conflict = false;
            for (int period = start; period < start + span; period += 1) {
                int key = key(day, period);
                if (teacherId != null
                        && teacherBusy.getOrDefault(teacherId, Set.of()).contains(key)) {
                    conflict = true;
                    break;
                }
                if (hardClass) {
                    for (Long classGroupId : targetLesson.getClassGroupIdSet()) {
                        if (classBusy.getOrDefault(classGroupId, Set.of()).contains(key)) {
                            conflict = true;
                            break;
                        }
                    }
                }
                if (conflict) {
                    break;
                }
                if (forbidden.contains(key)) {
                    conflict = true;
                    break;
                }
            }
            if (conflict) {
                continue;
            }
            int fridayPenalty = (avoidFridayAfternoon && day == 5
                    && start >= rules.firstPeriod("下午")) ? 1 : 0;
            int preferredDayPenalty = (preferredDay != null && day == preferredDay) ? 0 : 1;
            int originalDayPenalty = (day == originalDay) ? 0 : 1;
            int partPenalty = start <= rules.periodCounts().morning()
                    ? 0
                    : (start <= rules.periodCounts().morning() + rules.periodCounts().afternoon() ? 1 : 2);
            int periodDistance = (preferredDay != null && day == preferredDay && preferredPeriod != null)
                    ? Math.abs(start - preferredPeriod) : 0;
            candidates.add(new Candidate(
                    slot, fridayPenalty, preferredDayPenalty, periodDistance,
                    partPenalty, originalDayPenalty, day, start
            ));
        }

        candidates.sort(Comparator
                .comparingInt(Candidate::fridayPenalty)
                .thenComparingInt(Candidate::preferredDayPenalty)
                .thenComparingInt(Candidate::periodDistance)
                .thenComparingInt(Candidate::partPenalty)
                .thenComparingInt(Candidate::originalDayPenalty)
                .thenComparingInt(Candidate::day)
                .thenComparingInt(Candidate::start));

        List<AlternativeSlotDTO> result = new ArrayList<>();
        int checked = 0;
        int maxChecks = safeLimit + 2;
        for (Candidate candidate : candidates) {
            if (result.size() >= safeLimit || checked >= maxChecks) {
                break;
            }
            checked += 1;
            SwapCheckResult check = scheduleSolverService.checkSwap(lessonId, candidate.slot().getId());
            if (!check.isValid()) {
                continue;
            }
            int end = candidate.start() + span - 1;
            String dayName = dayName(candidate.day());
            String periodLabel = end == candidate.start()
                    ? "第" + candidate.start() + "节"
                    : "第" + candidate.start() + "-" + end + "节";
            result.add(new AlternativeSlotDTO(
                    candidate.slot().getId(),
                    candidate.day(),
                    dayName,
                    candidate.start(),
                    span,
                    dayName + " " + periodLabel,
                    "无硬约束冲突"
            ));
        }
        return result;
    }

    private Long teacherIdOf(Lesson lesson) {
        if (lesson.getTeacherId() != null) {
            return lesson.getTeacherId();
        }
        if (lesson.getTeachingTask() != null && lesson.getTeachingTask().getTeacher() != null) {
            return lesson.getTeachingTask().getTeacher().getId();
        }
        return null;
    }

    private int key(Integer day, Integer period) {
        return (day == null ? 0 : day) * 100 + (period == null ? 0 : period);
    }

    private String dayName(Integer day) {
        return day != null && day >= 1 && day < DAY_NAMES.length ? DAY_NAMES[day] : "周?";
    }

    private String localizeViolation(String violation) {
        if (violation == null) {
            return "";
        }
        return switch (violation) {
            case "Teacher conflict" -> "教师时间冲突";
            case "Class conflict" -> "班级时间冲突";
            case "Teacher forbidden slot" -> "教师禁排时段";
            case "Lesson overflow" -> "课程超出可排节次";
            case "Lesson crosses period" -> "课程跨越上下午/晚段";
            default -> violation;
        };
    }

    private int[] parsePeriodRange(String label) {
        if (label == null) {
            return null;
        }
        Matcher matcher = PERIOD_RANGE.matcher(label.trim());
        if (!matcher.matches()) {
            return null;
        }
        try {
            int start = Integer.parseInt(matcher.group(1));
            int end = matcher.group(2) == null ? start : Integer.parseInt(matcher.group(2));
            return end < start ? null : new int[] {start, end};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private record Candidate(
            Timeslot slot,
            int fridayPenalty,
            int preferredDayPenalty,
            int periodDistance,
            int partPenalty,
            int originalDayPenalty,
            int day,
            int start
    ) {
    }
}
