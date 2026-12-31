package com.icss.backend.modules.schedule.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.ClassLoadDTO;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.dto.PlanPlacementDTO;
import com.icss.backend.modules.schedule.dto.PlanScheduleVO;
import com.icss.backend.modules.schedule.dto.ScheduleAnalysisVO;
import com.icss.backend.modules.schedule.dto.ScheduleDraftVO;
import com.icss.backend.modules.schedule.dto.TeacherLoadDTO;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ScheduleAnalysisService {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    private final ScheduleService scheduleService;
    private final ScheduleDraftService draftService;
    private final SemesterRepository semesterRepository;
    private final CourseRepository courseRepository;
    private final ScheduleRuleService ruleService;

    public ScheduleAnalysisService(
            ScheduleService scheduleService,
            ScheduleDraftService draftService,
            SemesterRepository semesterRepository,
            CourseRepository courseRepository,
            ScheduleRuleService ruleService
    ) {
        this.scheduleService = scheduleService;
        this.draftService = draftService;
        this.semesterRepository = semesterRepository;
        this.courseRepository = courseRepository;
        this.ruleService = ruleService;
    }

    @Transactional(readOnly = true)
    public ScheduleAnalysisVO analyze(String semesterCode) {
        return analyze(semesterCode, null, null);
    }

    @Transactional(readOnly = true)
    public ScheduleAnalysisVO analyze(String semesterCode, String teacherFilterParam, String classNameFilterParam) {
        ScheduleAnalysisVO vo = new ScheduleAnalysisVO();
        if (!StringUtils.hasText(semesterCode)) {
            vo.setMessage("semester is required");
            return vo;
        }
        PlanScheduleVO plan = scheduleService.getLatestPlanSchedule(semesterCode);
        if (plan == null || plan.getItemCount() == null || plan.getItemCount() == 0) {
            vo.setMessage(plan != null && StringUtils.hasText(plan.getMessage())
                    ? plan.getMessage() : "该学期还没有已发布的排课方案");
            return vo;
        }

        vo.setPlanId(plan.getPlanId());
        vo.setPlanName(plan.getPlanName());
        vo.setVersionNo(plan.getVersionNo());
        vo.setStatus(plan.getStatus());

        List<AnalysisPlacement> placements = (plan.getPlacements() == null
                ? List.<PlanPlacementDTO>of() : plan.getPlacements()).stream()
                .map(this::fromPlan)
                .filter(Objects::nonNull)
                .toList();
        String teacherFilter = StringUtils.hasText(teacherFilterParam) ? teacherFilterParam.trim() : null;
        String classFilter = StringUtils.hasText(classNameFilterParam) ? classNameFilterParam.trim() : null;
        if (teacherFilter != null || classFilter != null) {
            placements = placements.stream()
                    .filter(placement -> teacherFilter == null
                            || teacherFilter.equals(placement.teacherName()))
                    .filter(placement -> classFilter == null
                            || classFilter.equals(placement.className()))
                    .toList();
        }
        vo.setTeacherFilter(teacherFilter);
        vo.setClassNameFilter(classFilter);
        if (placements.isEmpty()) {
            vo.setItemCount(0);
            vo.setMessage("该方案中没有匹配的教师/班级记录");
            return vo;
        }
        vo.setItemCount(placements.size());

        return computeMetrics(vo, placements, currentRules(semesterCode));
    }

    public ScheduleAnalysisVO analyzeDraft(
            String semesterCode,
            int slot,
            String teacherFilterParam,
            String classNameFilterParam
    ) {
        ScheduleAnalysisVO vo = new ScheduleAnalysisVO();
        if (!StringUtils.hasText(semesterCode)) {
            vo.setMessage("semester is required");
            return vo;
        }
        ScheduleDraftVO draft;
        try {
            draft = draftService.detail(semesterCode, slot);
        } catch (BusinessException error) {
            vo.setMessage(error.getMessage());
            return vo;
        }
        vo.setPlanName(draft.name());
        vo.setVersionNo((int) draft.version());
        vo.setStatus("draft");

        Optional<Semester> semester = semesterRepository.findByCode(semesterCode.trim());
        Map<Long, Course> courseMap = semester
                .map(value -> courseRepository.findBySemesterIdAndIsActive(value.getId(), 1).stream()
                        .collect(Collectors.toMap(Course::getId, course -> course)))
                .orElse(Collections.emptyMap());
        List<AnalysisPlacement> placements = (draft.placements() == null
                ? List.<PlacementDTO>of() : draft.placements()).stream()
                .map(placement -> fromDraft(placement, courseMap))
                .filter(Objects::nonNull)
                .toList();
        String teacherFilter = StringUtils.hasText(teacherFilterParam) ? teacherFilterParam.trim() : null;
        String classFilter = StringUtils.hasText(classNameFilterParam) ? classNameFilterParam.trim() : null;
        if (teacherFilter != null || classFilter != null) {
            placements = placements.stream()
                    .filter(placement -> teacherFilter == null || teacherFilter.equals(placement.teacherName()))
                    .filter(placement -> classFilter == null || classFilter.equals(placement.className()))
                    .toList();
        }
        vo.setTeacherFilter(teacherFilter);
        vo.setClassNameFilter(classFilter);
        if (placements.isEmpty()) {
            vo.setItemCount(0);
            vo.setMessage("该方案中没有匹配的教师/班级记录");
            return vo;
        }
        vo.setItemCount(placements.size());
        ScheduleRules rules = draft.rules() != null ? draft.rules()
                : semester.map(value -> ruleService.getLessonRules(value.getId())).orElse(null);
        return computeMetrics(vo, placements, rules);
    }

    private ScheduleRules currentRules(String semesterCode) {
        return semesterRepository.findByCode(semesterCode.trim())
                .map(semester -> ruleService.getLessonRules(semester.getId()))
                .orElse(null);
    }

    /** Analyze the exact snapshot supplied by a caller's short read transaction. */
    public com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis analyzeSnapshot(List<PlacementDTO> rows, Map<Long,Course> courses, ScheduleRules rules,
                                             String teacher, String className) {
        ScheduleAnalysisVO vo = new ScheduleAnalysisVO();
        vo.setStatus("saved");
        vo.setTeacherFilter(teacher); vo.setClassNameFilter(className);
        var placements = rows.stream().map(row -> fromDraft(row, courses)).filter(Objects::nonNull).toList();
        vo.setItemCount(placements.size());
        if (placements.isEmpty()) vo.setMessage("所选已保存课表没有匹配记录");
        else computeMetrics(vo, placements, rules);
        var daily = java.util.stream.IntStream.rangeClosed(1,7).mapToObj(day -> {
            var selected=placements.stream().filter(placement->placement.day()==day).toList();
            List<com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis.PartLoad> parts=new ArrayList<>();
            int mapped=0;
            for(int part=0;part<3;part++) {
                int count=0,blocks=0;java.util.SortedSet<Integer> occupied=new java.util.TreeSet<>();
                for(var placement:selected) {
                    boolean touches=false;
                    for(int period=placement.start();period<placement.start()+placement.span();period++) {
                        if(rules.partOf(period)==part) {count++;occupied.add(period);touches=true;}
                    }
                    if(touches)blocks++;
                }
                if(count==0)continue;
                int longest=0,current=0,previous=-2;
                for(int period:occupied) {current=period==previous+1?current+1:1;longest=Math.max(longest,current);previous=period;}
                parts.add(new com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis.PartLoad(
                        List.of("上午","下午","晚上").get(part),blocks,count,List.copyOf(occupied),longest));mapped+=count;
            }
            int total=selected.stream().mapToInt(AnalysisPlacement::span).sum();
            var occupied=new java.util.TreeSet<Integer>();
            for(var placement:selected)for(int period=placement.start();period<placement.start()+placement.span();period++)occupied.add(period);
            return new com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis.DailyLoad(day,DAY_NAMES[day],selected.size(),total,parts,total-mapped,
                    List.copyOf(occupied),longestDayRun(List.copyOf(occupied)));
        }).toList();
        var teachingDays=daily.stream().filter(load->load.classBlockCount()>0).map(load->load.day()).toList();
        var freeDays=daily.stream().filter(load->load.classBlockCount()==0).map(load->load.day()).toList();
        var freeWeekdays=freeDays.stream().filter(day->day<=5).toList();
        var distribution=new com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis.Distribution(
                teachingDays,teachingDays.size(),freeWeekdays,freeDays,
                longestDayRun(freeWeekdays),longestDayRun(freeDays),dayRuns(freeWeekdays),dayRuns(freeDays));
        return new com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis(vo,daily,distribution);
    }

    private int longestDayRun(List<Integer> days) {
        int longest=0,current=0,previous=-2;
        for(int day:days) {current=day==previous+1?current+1:1;longest=Math.max(longest,current);previous=day;}
        return longest;
    }

    private List<com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis.DayRun> dayRuns(List<Integer> days) {
        var runs=new ArrayList<com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis.DayRun>();
        for(int from=0;from<days.size();) {
            int to=from+1;
            while(to<days.size() && days.get(to)==days.get(to-1)+1)to++;
            var values=List.copyOf(days.subList(from,to));int start=values.get(0),end=values.get(values.size()-1);
            runs.add(new com.icss.backend.modules.schedule.dto.ScheduleSnapshotAnalysis.DayRun(start,end,values.size(),values,
                    DAY_NAMES[start]+(start==end?"":"至"+DAY_NAMES[end])));
            from=to;
        }
        return List.copyOf(runs);
    }

    private ScheduleAnalysisVO computeMetrics(
            ScheduleAnalysisVO vo,
            List<AnalysisPlacement> placements,
            ScheduleRules rules
    ) {
        int morning = rules == null ? 4 : rules.periodCounts().morning();
        int afternoon = rules == null ? 4 : rules.periodCounts().afternoon();
        int evening = rules == null ? 4 : rules.periodCounts().evening();
        int afternoonStart = morning + 1;
        int afternoonEnd = morning + afternoon;
        int total = morning + afternoon + evening;

        Set<String> teacherNames = new HashSet<>();
        Set<String> classNames = new HashSet<>();
        Set<String> courseKeys = new HashSet<>();
        int morningPeriods = 0;
        int afternoonPeriods = 0;
        int eveningPeriods = 0;
        int fridayAfternoonCount = 0;

        Map<String, Integer> classWeeklyPeriods = new HashMap<>();
        Map<String, Map<Integer, Set<Integer>>> classDayPeriods = new HashMap<>();
        Map<String, Integer> classFridayAfternoon = new HashMap<>();
        Map<String, Set<String>> teacherOccurrenceKeys = new HashMap<>();
        Map<String, List<Occurrence>> teacherOccurrences = new HashMap<>();

        for (AnalysisPlacement placement : placements) {
            int day = placement.day();
            int start = placement.start();
            int span = placement.span();
            int end = start + span - 1;
            for (int period = start; period <= end; period += 1) {
                if (period < 1 || period > total) {
                    continue;
                }
                if (period <= morning) {
                    morningPeriods += 1;
                } else if (period <= afternoonEnd) {
                    afternoonPeriods += 1;
                } else {
                    eveningPeriods += 1;
                }
            }
            boolean fridayAfternoonItem = day == 5 && start >= afternoonStart && start <= afternoonEnd;
            if (fridayAfternoonItem) {
                fridayAfternoonCount += 1;
            }

            String className = placement.className();
            if (className != null) {
                classNames.add(className);
                classWeeklyPeriods.merge(className, span, Integer::sum);
                classDayPeriods
                        .computeIfAbsent(className, ignored -> new HashMap<>())
                        .computeIfAbsent(day, ignored -> new HashSet<>())
                        .addAll(periodSet(start, span));
                if (fridayAfternoonItem) {
                    classFridayAfternoon.merge(className, 1, Integer::sum);
                }
            }

            if (placement.courseId() != null) {
                courseKeys.add("id:" + placement.courseId());
            } else if (placement.courseName() != null) {
                courseKeys.add("name:" + placement.courseName());
            }

            String teacherName = placement.teacherName();
            if (teacherName != null) {
                teacherNames.add(teacherName);
                String occurrenceKey = teacherName + "|" + placement.courseId()
                        + "|" + day + "|" + start + "|" + span;
                Set<String> keys = teacherOccurrenceKeys.computeIfAbsent(teacherName, ignored -> new HashSet<>());
                if (keys.add(occurrenceKey)) {
                    teacherOccurrences.computeIfAbsent(teacherName, ignored -> new ArrayList<>())
                            .add(new Occurrence(teacherName, placement.courseId(), day, start, span));
                }
            }
        }

        vo.setTeacherCount(teacherNames.size());
        vo.setClassCount(classNames.size());
        vo.setCourseCount(courseKeys.size());
        vo.setMorningPeriods(morningPeriods);
        vo.setAfternoonPeriods(afternoonPeriods);
        vo.setEveningPeriods(eveningPeriods);
        vo.setFridayAfternoonCount(fridayAfternoonCount);

        List<TeacherLoadDTO> teacherLoads = new ArrayList<>();
        for (Map.Entry<String, List<Occurrence>> entry : teacherOccurrences.entrySet()) {
            List<Occurrence> occurrences = entry.getValue();
            int weeklyPeriods = occurrences.stream().mapToInt(Occurrence::span).sum();
            Map<Integer, Integer> dailyPeriods = new HashMap<>();
            for (Occurrence occurrence : occurrences) {
                dailyPeriods.merge(occurrence.day(), occurrence.span(), Integer::sum);
            }
            int maxDailyPeriods = dailyPeriods.values().stream()
                    .mapToInt(Integer::intValue).max().orElse(0);
            teacherLoads.add(new TeacherLoadDTO(
                    entry.getKey(), weeklyPeriods, dailyPeriods.size(), maxDailyPeriods
            ));
        }
        teacherLoads.sort(Comparator.comparingInt(TeacherLoadDTO::getWeeklyPeriods).reversed()
                .thenComparing(TeacherLoadDTO::getTeacherName));
        vo.setTopTeachers(teacherLoads.stream().limit(5).toList());

        List<ClassLoadDTO> classLoads = new ArrayList<>();
        for (String className : classNames) {
            Map<Integer, Set<Integer>> dayPeriods = classDayPeriods.getOrDefault(className, Collections.emptyMap());
            int maxDailyPeriods = dayPeriods.values().stream()
                    .mapToInt(Set::size).max().orElse(0);
            int gapCount = dayPeriods.values().stream()
                    .mapToInt(periods -> gapsWithinParts(periods, morning, afternoonEnd, total))
                    .sum();
            classLoads.add(new ClassLoadDTO(
                    className,
                    classWeeklyPeriods.getOrDefault(className, 0),
                    maxDailyPeriods,
                    gapCount,
                    classFridayAfternoon.getOrDefault(className, 0)
            ));
        }
        classLoads.sort(Comparator.comparingInt(ClassLoadDTO::getWeeklyPeriods).reversed()
                .thenComparing(ClassLoadDTO::getClassName));
        vo.setTopClasses(classLoads.stream().limit(5).toList());

        Map<String, List<AnalysisPlacement>> byClass = placements.stream()
                .filter(placement -> placement.className() != null)
                .collect(Collectors.groupingBy(
                        AnalysisPlacement::className,
                        LinkedHashMap::new,
                        Collectors.toList()
                ));
        int classOverlapCount = 0;
        List<String> classOverlapExamples = new ArrayList<>();
        for (Map.Entry<String, List<AnalysisPlacement>> entry : byClass.entrySet()) {
            List<AnalysisPlacement> items = entry.getValue();
            for (int left = 0; left < items.size(); left += 1) {
                for (int right = left + 1; right < items.size(); right += 1) {
                    AnalysisPlacement a = items.get(left);
                    AnalysisPlacement b = items.get(right);
                    if (!overlaps(a, b)) {
                        continue;
                    }
                    classOverlapCount += 1;
                    if (classOverlapExamples.size() < 5) {
                        classOverlapExamples.add(entry.getKey() + " " + formatTime(a) + "："
                                + valueOrDash(a.courseName()) + " / " + valueOrDash(b.courseName()));
                    }
                }
            }
        }
        vo.setClassOverlapCount(classOverlapCount);
        vo.setClassOverlapExamples(classOverlapExamples);

        int teacherOverlapCount = 0;
        List<String> teacherOverlapExamples = new ArrayList<>();
        for (Map.Entry<String, List<Occurrence>> entry : teacherOccurrences.entrySet()) {
            List<Occurrence> items = entry.getValue();
            for (int left = 0; left < items.size(); left += 1) {
                for (int right = left + 1; right < items.size(); right += 1) {
                    Occurrence a = items.get(left);
                    Occurrence b = items.get(right);
                    if (!overlaps(a, b)) {
                        continue;
                    }
                    teacherOverlapCount += 1;
                    if (teacherOverlapExamples.size() < 5) {
                        teacherOverlapExamples.add(entry.getKey() + " " + dayName(a.day())
                                + " " + formatPeriod(a.start(), a.span())
                                + " / " + formatPeriod(b.start(), b.span()));
                    }
                }
            }
        }
        vo.setTeacherOverlapCount(teacherOverlapCount);
        vo.setTeacherOverlapExamples(teacherOverlapExamples);

        List<String> issues = new ArrayList<>();
        if (fridayAfternoonCount > 0) {
            issues.add("周五下午有 " + fridayAfternoonCount + " 节班级课");
        }
        if (classOverlapCount > 0) {
            issues.add("班级时间重叠 " + classOverlapCount + " 处（当前方案规则允许课程重叠，属软约束）");
        }
        if (teacherOverlapCount > 0) {
            issues.add("教师时间冲突 " + teacherOverlapCount + " 处（硬约束异常，需要检查）");
        }
        if (eveningPeriods > 0) {
            issues.add("晚上有 " + eveningPeriods + " 节");
        }
        if (!vo.getTopTeachers().isEmpty()) {
            TeacherLoadDTO top = vo.getTopTeachers().get(0);
            if (top.getMaxDailyPeriods() != null && top.getMaxDailyPeriods() >= 6) {
                issues.add(top.getTeacherName() + " 单日最高 " + top.getMaxDailyPeriods() + " 节，负载偏高");
            }
        }
        if (!vo.getTopClasses().isEmpty()) {
            ClassLoadDTO top = vo.getTopClasses().get(0);
            if (top.getMaxDailyPeriods() != null && top.getMaxDailyPeriods() >= 8) {
                issues.add(top.getClassName() + " 单日最高 " + top.getMaxDailyPeriods() + " 节");
            }
        }
        if (issues.isEmpty()) {
            issues.add("未发现明显的硬冲突或高负载问题");
        }
        vo.setIssues(issues);
        return vo;
    }

    private Set<Integer> periodSet(int start, int span) {
        Set<Integer> periods = new HashSet<>();
        for (int period = start; period < start + span; period += 1) {
            periods.add(period);
        }
        return periods;
    }

    private int gapsWithinParts(Set<Integer> periods, int morningEnd, int afternoonEnd, int total) {
        return gapsInRange(periods, 1, morningEnd)
                + gapsInRange(periods, morningEnd + 1, afternoonEnd)
                + gapsInRange(periods, afternoonEnd + 1, total);
    }

    private int gapsInRange(Set<Integer> periods, int from, int to) {
        List<Integer> values = periods.stream()
                .filter(period -> period >= from && period <= to)
                .sorted()
                .toList();
        if (values.size() < 2) {
            return 0;
        }
        int min = values.get(0);
        int max = values.get(values.size() - 1);
        return (max - min + 1) - values.size();
    }

    private AnalysisPlacement fromPlan(PlanPlacementDTO placement) {
        if (placement.getDayOfWeek() == null || placement.getStartUnit() == null) {
            return null;
        }
        return new AnalysisPlacement(
                placement.getDayOfWeek(),
                placement.getStartUnit(),
                placement.getSpan() == null ? 1 : placement.getSpan(),
                placement.getClassName(),
                placement.getCourseId(),
                placement.getCourseName(),
                placement.getTeacherName()
        );
    }

    private AnalysisPlacement fromDraft(PlacementDTO placement, Map<Long, Course> courses) {
        int day = dayIndex(placement.getDay());
        if (day < 1 || placement.getStartUnit() == null) {
            return null;
        }
        Course course = placement.getCourseId() == null ? null : courses.get(placement.getCourseId());
        return new AnalysisPlacement(
                day,
                placement.getStartUnit(),
                placement.getSpan() == null ? 1 : placement.getSpan(),
                placement.getClassName(),
                placement.getCourseId(),
                course == null ? null : course.getCourseName(),
                course == null ? null : course.getTeacherName()
        );
    }

    private int dayIndex(String day) {
        if (day == null) {
            return 0;
        }
        for (int index = 1; index < DAY_NAMES.length; index += 1) {
            if (DAY_NAMES[index].equals(day.trim())) {
                return index;
            }
        }
        return 0;
    }

    private boolean overlaps(AnalysisPlacement a, AnalysisPlacement b) {
        if (a.day() != b.day()) {
            return false;
        }
        int aEnd = a.start() + a.span() - 1;
        int bEnd = b.start() + b.span() - 1;
        return !(aEnd < b.start() || bEnd < a.start());
    }

    private boolean overlaps(Occurrence a, Occurrence b) {
        if (a.day() != b.day()) {
            return false;
        }
        int aEnd = a.start() + a.span() - 1;
        int bEnd = b.start() + b.span() - 1;
        return !(aEnd < b.start() || bEnd < a.start());
    }

    private String formatTime(AnalysisPlacement placement) {
        return dayName(placement.day()) + " " + formatPeriod(placement.start(), placement.span());
    }

    private String formatPeriod(int start, int span) {
        int end = start + span - 1;
        return end == start ? "第" + start + "节" : "第" + start + "-" + end + "节";
    }

    private String dayName(Integer day) {
        return day != null && day >= 1 && day < DAY_NAMES.length ? DAY_NAMES[day] : "周?";
    }

    private String valueOrDash(String value) {
        return StringUtils.hasText(value) ? value : "-";
    }

    private record Occurrence(String teacherName, Long courseId, int day, int start, int span) {
    }

    private record AnalysisPlacement(int day, int start, int span, String className,
            Long courseId, String courseName, String teacherName) {
    }
}
