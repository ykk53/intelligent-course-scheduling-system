package com.icss.backend.modules.schedule.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.dto.BatchMovePlanDTO;
import com.icss.backend.modules.schedule.dto.BatchMoveRequest;
import com.icss.backend.modules.schedule.dto.BatchPlanResult;
import com.icss.backend.modules.schedule.entity.ClassGroup;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.TeacherPreferenceRepository;
import com.icss.backend.modules.schedule.repository.TimeslotRepository;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class BatchLessonMoveService {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final Pattern PERIOD_RANGE = Pattern.compile("^(\\d{1,2})(?:\\s*-\\s*(\\d{1,2}))?$");
    private static final int MAX_BATCH_SIZE = 12;

    private final LessonRepository lessonRepository;
    private final TimeslotRepository timeslotRepository;
    private final ClassGroupRepository classGroupRepository;
    private final TeacherPreferenceRepository teacherPreferenceRepository;
    private final ScheduleRuleService ruleService;
    private final ScheduleSolverService scheduleSolverService;

    public BatchLessonMoveService(
            LessonRepository lessonRepository,
            TimeslotRepository timeslotRepository,
            ClassGroupRepository classGroupRepository,
            TeacherPreferenceRepository teacherPreferenceRepository,
            ScheduleRuleService ruleService,
            ScheduleSolverService scheduleSolverService
    ) {
        this.lessonRepository = lessonRepository;
        this.timeslotRepository = timeslotRepository;
        this.classGroupRepository = classGroupRepository;
        this.teacherPreferenceRepository = teacherPreferenceRepository;
        this.ruleService = ruleService;
        this.scheduleSolverService = scheduleSolverService;
    }

    @Transactional(readOnly = true)
    public BatchPlanResult plan(
            Long semesterId,
            String teacherName,
            List<Long> classGroupIds,
            Integer sourceDay,
            String sourcePart,
            Integer targetDay,
            String targetPart
    ) {
        BatchPlanResult result = new BatchPlanResult();
        if (semesterId == null) {
            result.setMessage("缺少学期信息");
            return result;
        }
        ScheduleRules rules = ruleService.getLessonRules(semesterId);
        List<Lesson> allLessons = lessonRepository.findAssignedBySemesterId(semesterId);
        if (allLessons.isEmpty()) {
            result.setMessage("该学期还没有已排课程");
            return result;
        }
        List<Timeslot> timeslots = timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
        ScheduleRuleSupport.attach(allLessons, timeslots, rules);
        Map<Long, String> classNames = classGroupRepository.findBySemesterId(semesterId).stream()
                .collect(Collectors.toMap(ClassGroup::getId, ClassGroup::getClassName));

        Set<Long> classFilter = classGroupIds == null ? Set.of() : new HashSet<>(classGroupIds);
        List<Lesson> candidates = allLessons.stream()
                .filter(lesson -> lesson.getTimeslot() != null)
                .filter(lesson -> !StringUtils.hasText(teacherName)
                        || teacherName.equals(teacherNameOf(lesson)))
                .filter(lesson -> classFilter.isEmpty()
                        || !Collections.disjoint(lesson.getClassGroupIdSet(), classFilter))
                .filter(lesson -> sourceDay == null
                        || sourceDay.equals(lesson.getTimeslot().getDayOfWeek()))
                .filter(lesson -> !StringUtils.hasText(sourcePart)
                        || sourcePart.equals(partName(rules, lesson.getTimeslot().getPeriodNumber())))
                .sorted(Comparator.comparingInt((Lesson lesson) -> spanOf(lesson)).reversed()
                        .thenComparing(Comparator.comparingInt(
                                (Lesson lesson) -> lesson.getClassGroupIdSet().size()).reversed())
                        .thenComparing(Lesson::getId))
                .toList();
        result.setMatchedCount(candidates.size());
        if (candidates.isEmpty()) {
            result.setMessage("没有找到符合条件的课程");
            return result;
        }
        if (candidates.size() > MAX_BATCH_SIZE) {
            result.setMessage("一次最多调整 " + MAX_BATCH_SIZE + " 节课，请缩小教师/班级或时间范围");
            return result;
        }

        Set<Long> movingIds = candidates.stream().map(Lesson::getId).collect(Collectors.toSet());
        Map<Long, Set<Integer>> teacherBusy = new HashMap<>();
        Map<Long, Set<Integer>> classBusy = new HashMap<>();
        for (Lesson lesson : allLessons) {
            if (movingIds.contains(lesson.getId()) || lesson.getTimeslot() == null) {
                continue;
            }
            addOccupancy(teacherBusy, classBusy, lesson);
        }

        Map<Long, Set<Integer>> forbiddenByTeacher = new HashMap<>();
        for (TeacherPreference preference : teacherPreferenceRepository.findBySemesterId(semesterId)) {
            if (preference.getTeacher() == null
                    || preference.getTeacher().getId() == null
                    || preference.getPreferenceLevel() == null
                    || preference.getPreferenceLevel() >= 0
                    || preference.getDayOfWeek() == null) {
                continue;
            }
            int[] range = parsePeriodRange(preference.getPeriodLabel());
            if (range == null) {
                continue;
            }
            Set<Integer> forbidden = forbiddenByTeacher.computeIfAbsent(
                    preference.getTeacher().getId(), ignored -> new HashSet<>());
            for (int period = range[0]; period <= range[1]; period += 1) {
                forbidden.add(key(preference.getDayOfWeek(), period));
            }
        }

        boolean hardClass = !Boolean.TRUE.equals(rules.allowCourseOverlap());
        Set<Integer> movingClassBusy = new HashSet<>();
        for (Lesson lesson : candidates) {
            int span = spanOf(lesson);
            int currentDay = lesson.getTimeslot().getDayOfWeek();
            int currentPeriod = lesson.getTimeslot().getPeriodNumber();
            String currentPart = partName(rules, currentPeriod);
            int day = targetDay != null ? targetDay : currentDay;
            String part = StringUtils.hasText(targetPart) ? targetPart : currentPart;
            if (day == currentDay && part.equals(currentPart)) {
                result.getFailures().add(courseName(lesson) + " / " + classNamesFor(lesson, classNames)
                        + "：目标时段与原时段相同");
                continue;
            }
            Long teacherId = teacherIdOf(lesson);
            Set<Long> classes = lesson.getClassGroupIdSet();
            Set<Integer> teacherForbidden = forbiddenByTeacher.getOrDefault(
                    teacherId, Set.of());
            Timeslot best = null;
            int bestOverlap = Integer.MAX_VALUE;
            for (Timeslot slot : lesson.getTimeslotRange()) {
                if (slot.getDayOfWeek() == null || slot.getDayOfWeek() != day) {
                    continue;
                }
                if (!part.equals(partName(rules, slot.getPeriodNumber()))) {
                    continue;
                }
                if (slot.getId().equals(lesson.getTimeslot().getId())) {
                    continue;
                }
                boolean conflict = false;
                int overlap = 0;
                for (int period = slot.getPeriodNumber(); period < slot.getPeriodNumber() + span; period += 1) {
                    int slotKey = key(day, period);
                    if (teacherId != null
                            && teacherBusy.getOrDefault(teacherId, Set.of()).contains(slotKey)) {
                        conflict = true;
                        break;
                    }
                    if (movingClassBusy.contains(slotKey)) {
                        conflict = true;
                        break;
                    }
                    if (hardClass) {
                        for (Long classGroupId : classes) {
                            if (classBusy.getOrDefault(classGroupId, Set.of()).contains(slotKey)) {
                                conflict = true;
                                break;
                            }
                        }
                    }
                    if (conflict) {
                        break;
                    }
                    if (teacherForbidden.contains(slotKey)) {
                        conflict = true;
                        break;
                    }
                    for (Long classGroupId : classes) {
                        if (classBusy.getOrDefault(classGroupId, Set.of()).contains(slotKey)) {
                            overlap += 1;
                        }
                    }
                }
                if (conflict) {
                    continue;
                }
                if (overlap < bestOverlap
                        || (overlap == bestOverlap && best != null
                        && slot.getPeriodNumber() < best.getPeriodNumber())) {
                    best = slot;
                    bestOverlap = overlap;
                }
            }
            if (best == null) {
                result.getFailures().add(courseName(lesson) + " / " + classNamesFor(lesson, classNames)
                        + "：目标时段没有可用位置");
                continue;
            }
            for (int period = best.getPeriodNumber(); period < best.getPeriodNumber() + span; period += 1) {
                int slotKey = key(day, period);
                if (teacherId != null) {
                    teacherBusy.computeIfAbsent(teacherId, ignored -> new HashSet<>()).add(slotKey);
                }
                movingClassBusy.add(slotKey);
            }
            result.getMoves().add(new BatchMovePlanDTO(
                    lesson.getId(),
                    lesson.getTimeslot().getId(),
                    best.getId(),
                    courseName(lesson),
                    teacherNameOf(lesson),
                    classNamesFor(lesson, classNames),
                    formatTime(currentDay, currentPeriod, span),
                    formatTime(day, best.getPeriodNumber(), span),
                    bestOverlap
            ));
        }

        if (result.getMoves().isEmpty() && result.getFailures().isEmpty()) {
            result.setMessage("没有可执行的调课");
        }
        return result;
    }

    @Transactional
    public int apply(List<BatchMoveRequest> moves) {
        if (moves == null || moves.isEmpty()) {
            throw new BusinessException(4002, "没有可执行的调课");
        }
        int applied = 0;
        for (BatchMoveRequest move : moves) {
            validateMove(move);
            Lesson lesson = lessonRepository.findById(move.getLessonId())
                    .orElseThrow(() -> new BusinessException(4004, "lesson not found: " + move.getLessonId()));
            if (lesson.getTimeslot() == null
                    || !lesson.getTimeslot().getId().equals(move.getSourceTimeslotId())) {
                throw new BusinessException(4002, "课表已变化，请重新预览批量调课");
            }
            scheduleSolverService.forceUpdateLesson(move.getLessonId(), move.getTargetTimeslotId());
            applied += 1;
        }
        return applied;
    }

    @Transactional
    public int restore(List<BatchMoveRequest> moves) {
        if (moves == null || moves.isEmpty()) {
            throw new BusinessException(4002, "没有可撤销的调课");
        }
        int restored = 0;
        for (BatchMoveRequest move : moves) {
            validateMove(move);
            Lesson lesson = lessonRepository.findById(move.getLessonId())
                    .orElseThrow(() -> new BusinessException(4004, "lesson not found: " + move.getLessonId()));
            if (lesson.getTimeslot() == null
                    || !lesson.getTimeslot().getId().equals(move.getTargetTimeslotId())) {
                throw new BusinessException(4002, "课表已变化，无法撤销该批调课");
            }
            scheduleSolverService.forceUpdateLesson(move.getLessonId(), move.getSourceTimeslotId());
            restored += 1;
        }
        return restored;
    }

    private void validateMove(BatchMoveRequest move) {
        if (move == null || move.getLessonId() == null
                || move.getSourceTimeslotId() == null
                || move.getTargetTimeslotId() == null) {
            throw new BusinessException(4002, "批量调课参数不完整");
        }
    }

    private void addOccupancy(
            Map<Long, Set<Integer>> teacherBusy,
            Map<Long, Set<Integer>> classBusy,
            Lesson lesson
    ) {
        int start = lesson.getTimeslot().getPeriodNumber();
        int span = spanOf(lesson);
        Long teacherId = teacherIdOf(lesson);
        for (int period = start; period < start + span; period += 1) {
            int slotKey = key(lesson.getTimeslot().getDayOfWeek(), period);
            if (teacherId != null) {
                teacherBusy.computeIfAbsent(teacherId, ignored -> new HashSet<>()).add(slotKey);
            }
            for (Long classGroupId : lesson.getClassGroupIdSet()) {
                classBusy.computeIfAbsent(classGroupId, ignored -> new HashSet<>()).add(slotKey);
            }
        }
    }

    private int spanOf(Lesson lesson) {
        return lesson.getSpanUnits() == null ? 1 : lesson.getSpanUnits();
    }

    private Long teacherIdOf(Lesson lesson) {
        if (lesson.getTeacherId() != null) {
            return lesson.getTeacherId();
        }
        return lesson.getTeachingTask() != null && lesson.getTeachingTask().getTeacher() != null
                ? lesson.getTeachingTask().getTeacher().getId() : null;
    }

    private String teacherNameOf(Lesson lesson) {
        return lesson.getTeachingTask() != null && lesson.getTeachingTask().getTeacher() != null
                ? lesson.getTeachingTask().getTeacher().getName() : "-";
    }

    private String courseName(Lesson lesson) {
        return lesson.getTeachingTask() != null && lesson.getTeachingTask().getCourse() != null
                ? lesson.getTeachingTask().getCourse().getCourseName() : "-";
    }

    private String classNamesFor(Lesson lesson, Map<Long, String> classNames) {
        List<String> names = lesson.getClassGroupIdSet().stream()
                .map(classNames::get)
                .filter(Objects::nonNull)
                .toList();
        return names.isEmpty() ? "-" : String.join("、", names);
    }

    private String partName(ScheduleRules rules, Integer period) {
        if (period == null) {
            return "";
        }
        int part = rules.partOf(period);
        if (part == 0) {
            return "上午";
        }
        if (part == 1) {
            return "下午";
        }
        return part == 2 ? "晚上" : "";
    }

    private String formatTime(Integer day, int start, int span) {
        int end = start + span - 1;
        String period = end == start ? "第" + start + "节" : "第" + start + "-" + end + "节";
        return dayName(day) + " " + period;
    }

    private String dayName(Integer day) {
        return day != null && day >= 1 && day < DAY_NAMES.length ? DAY_NAMES[day] : "周?";
    }

    private int key(Integer day, Integer period) {
        return (day == null ? 0 : day) * 100 + (period == null ? 0 : period);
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
}
