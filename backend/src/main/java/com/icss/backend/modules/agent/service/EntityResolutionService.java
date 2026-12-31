package com.icss.backend.modules.agent.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.EntityCandidateVO;
import com.icss.backend.modules.agent.dto.EntityResolutionVO;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.entity.ClassGroup;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import com.icss.backend.modules.schedule.repository.TeacherRepository;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class EntityResolutionService {

    private static final Pattern TEACHER_SUFFIX = Pattern.compile("(老师|教师)$");
    private static final Pattern GRADE_4 = Pattern.compile("(20\\d{2})\\s*级");
    private static final Pattern GRADE_2 = Pattern.compile("(\\d{2})\\s*级");
    private static final Pattern GRADE_PREFIX = Pattern.compile("^\\s*(20\\d{2})");
    private static final Pattern CLASS_NO = Pattern.compile("(\\d{1,2})\\s*班");
    private static final Pattern CLASS_NO_CN = Pattern.compile("([一二三四五六七八九十])\\s*班");
    private static final Pattern CLASS_NAME_PARTS = Pattern.compile("^(.*?)(\\d{2})(\\d+)$");

    private static final Map<String, Integer> CN_NUMBERS = Map.ofEntries(
            Map.entry("一", 1),
            Map.entry("二", 2),
            Map.entry("三", 3),
            Map.entry("四", 4),
            Map.entry("五", 5),
            Map.entry("六", 6),
            Map.entry("七", 7),
            Map.entry("八", 8),
            Map.entry("九", 9),
            Map.entry("十", 10)
    );

    private static final Map<String, String> MAJOR_ALIASES = new LinkedHashMap<>();

    static {
        MAJOR_ALIASES.put("计算机科学与技术", "计算机");
        MAJOR_ALIASES.put("软件工程", "软工");
        MAJOR_ALIASES.put("地理信息科学", "地信");
        MAJOR_ALIASES.put("教育技术学", "教技");
        MAJOR_ALIASES.put("视觉传达设计", "视传");
        MAJOR_ALIASES.put("环境设计", "环设");
        MAJOR_ALIASES.put("公共艺术", "公艺");
        MAJOR_ALIASES.put("知识产权", "知产");
        MAJOR_ALIASES.put("临床医学", "临床");
        MAJOR_ALIASES.put("口腔医学", "口腔");
    }

    private final TeacherRepository teacherRepository;
    private final ClassGroupRepository classGroupRepository;
    private final SemesterRepository semesterRepository;

    public EntityResolutionService(
            TeacherRepository teacherRepository,
            ClassGroupRepository classGroupRepository,
            SemesterRepository semesterRepository
    ) {
        this.teacherRepository = teacherRepository;
        this.classGroupRepository = classGroupRepository;
        this.semesterRepository = semesterRepository;
    }

    public EntityResolutionVO resolve(String type, String name, String semesterCode) {
        String normalizedType = type == null ? "" : type.trim().toLowerCase();
        if ("teacher".equals(normalizedType)) {
            return resolveTeacher(name);
        }
        if ("class".equals(normalizedType)) {
            return resolveClass(name, semesterCode, false);
        }
        EntityResolutionVO vo = base(normalizedType, name);
        vo.setStatus("not_found");
        vo.setNote("不支持的实体类型: " + type);
        return vo;
    }

    /** v3 cannot resolve a missing class by silently searching unrelated semesters. */
    public EntityResolutionVO resolveWithinSemester(String type, String name, String semesterCode) {
        if (!StringUtils.hasText(semesterCode)) throw new BusinessException(4001, "请指定查询学期");
        return "class".equals(type) ? resolveClass(name, semesterCode, true)
                : "teacher".equals(type) ? resolveTeacher(name,true) : resolve(type, name, semesterCode);
    }

    private EntityResolutionVO resolveTeacher(String name) {
        return resolveTeacher(name,false);
    }

    private EntityResolutionVO resolveTeacher(String name,boolean strictIdentity) {
        EntityResolutionVO vo = base("teacher", name);
        String raw = name == null ? "" : name.trim();
        List<Teacher> teachers = teacherRepository.findByIsActive(1);
        // A suffix may be part of the registered name. Prefer the full name
        // before interpreting 老师/教师 as a form of address.
        String fullQuery = normalize(raw);
        if (StringUtils.hasText(fullQuery)) {
            List<Teacher> fullExact = teachers.stream()
                    .filter(teacher -> normalize(teacher.getName()).equals(fullQuery)).toList();
            if (fullExact.size() == 1) return resolvedTeacher(vo, fullExact.get(0).getName(), "");
            if (fullExact.size() > 1) return ambiguousTeachers(vo, fullExact, 0);
        }
        String query = normalize(TEACHER_SUFFIX.matcher(raw).replaceAll(""));
        if (!StringUtils.hasText(query)) {
            vo.setStatus("not_found");
            vo.setNote("请提供教师姓名");
            return vo;
        }

        List<Teacher> exact = teachers.stream()
                .filter(teacher -> normalize(teacher.getName()).equals(query))
                .toList();
        if (exact.size() == 1) {
            if(strictIdentity) {
                ambiguousTeachers(vo,exact,0);vo.setNote("仅匹配到去称呼后的名称，请核对完整登记名");return vo;
            }
            return resolvedTeacher(vo, exact.get(0).getName(), "");
        }
        if (exact.size() > 1) {
            return ambiguousTeachers(vo, exact, 0);
        }

        int threshold = query.length() >= 3 ? 1 : 0;
        List<ScoredTeacher> scored = new ArrayList<>();
        for (Teacher teacher : teachers) {
            int distance = distance(normalize(teacher.getName()), query);
            if (distance <= threshold) {
                scored.add(new ScoredTeacher(teacher, distance));
            }
        }
        scored.sort(Comparator.comparingInt(ScoredTeacher::distance)
                .thenComparing(item -> item.teacher().getName()));

        if (scored.size() == 1) {
            Teacher teacher = scored.get(0).teacher();
            if(strictIdentity) {
                ambiguousTeachers(vo,List.of(teacher),scored.get(0).distance());
                vo.setNote("仅找到相近教师名称，不能自动视为同一人，请核对完整登记名");return vo;
            }
            return resolvedTeacher(vo, teacher.getName(), "已按 " + teacher.getName() + " 查询");
        }
        if (scored.size() > 1) {
            vo.setStatus("ambiguous");
            for (ScoredTeacher item : scored) {
                vo.getCandidates().add(new EntityCandidateVO(
                        item.teacher().getName(), null, null, item.distance()
                ));
            }
            vo.setNote("匹配到多位教师，请确认是哪一位");
            return vo;
        }

        vo.setStatus("not_found");
        vo.setNote("未找到教师：" + raw);
        return vo;
    }

    private EntityResolutionVO resolveClass(String name, String semesterCode, boolean strictScope) {
        EntityResolutionVO vo = base("class", name);
        String query = normalize(name);
        if (!StringUtils.hasText(query)) {
            vo.setStatus("not_found");
            vo.setNote("请提供班级名称");
            return vo;
        }

        Long semesterId = resolveSemesterId(semesterCode);
        List<ClassGroup> groups = semesterId == null
                ? classGroupRepository.findAll()
                : classGroupRepository.findBySemesterId(semesterId);
        if (groups.isEmpty() && !strictScope) {
            groups = classGroupRepository.findAll();
        }
        if (groups.isEmpty()) {
            vo.setStatus("not_found");
            vo.setNote("当前没有班级数据");
            return vo;
        }

        List<ClassGroup> exact = groups.stream()
                .filter(group -> normalize(group.getClassName()).equals(query))
                .toList();
        if (exact.size() == 1) {
            return resolvedClass(vo, exact.get(0), "");
        }
        if (exact.size() > 1) {
            return ambiguousClasses(vo, exact);
        }

        // Parentheses delimit a qualifier; their contents remain part of the identity.
        // Resolve only a unique spelling-equivalent registration, never a missing qualifier.
        if(strictScope) {
            String spelling=classSpelling(name);
            List<ClassGroup> formatted=groups.stream().filter(group->classSpelling(group.getClassName()).equals(spelling)).toList();
            if(formatted.size()==1)return resolvedClass(vo,formatted.get(0),"已按完整登记名核对书写格式");
            if(formatted.size()>1)return ambiguousClasses(vo,formatted);
        }

        String aliased = applyMajorAliases(query);
        if (!aliased.equals(query)) {
            List<ClassGroup> aliasExact = groups.stream()
                    .filter(group -> normalize(group.getClassName()).equals(aliased))
                    .toList();
            if (aliasExact.size() == 1) {
                return resolvedClass(vo, aliasExact.get(0), "已按 " + aliasExact.get(0).getClassName() + " 查询");
            }
        }

        Integer grade = extractGrade(query);
        Integer classNo = extractClassNumber(aliased);
        String majorPrefix = extractMajorPrefix(aliased);
        if (classNo != null && StringUtils.hasText(majorPrefix)) {
            List<ClassGroup> matches = groups.stream()
                    .filter(group -> normalize(group.getClassName()).startsWith(majorPrefix))
                    .filter(group -> {
                        Integer number = classNumberFromName(normalize(group.getClassName()));
                        return number != null && number.equals(classNo);
                    })
                    .filter(group -> {
                        if (grade == null) {
                            return true;
                        }
                        Integer year = classYearFromName(normalize(group.getClassName()));
                        return year != null && year.equals(grade);
                    })
                    .toList();
            if (matches.size() == 1) {
                if(strictScope) {
                    ambiguousClasses(vo,matches);vo.setNote("仅匹配到班级名称要素候选，请核对完整登记名");return vo;
                }
                ClassGroup group = matches.get(0);
                return resolvedClass(vo, group, grade == null ? "" : "已按 " + group.getClassName() + " 查询");
            }
            if (matches.size() > 1) {
                return ambiguousClasses(vo, matches);
            }
        }

        List<ClassGroup> fuzzy = groups.stream()
                .filter(group -> distance(normalize(group.getClassName()), query) <= 1)
                .toList();
        if (fuzzy.size() == 1) {
            if(strictScope) {
                ambiguousClasses(vo,fuzzy);vo.setNote("仅找到相近班级名称，不能自动视为同一班级，请核对完整登记名");return vo;
            }
            return resolvedClass(vo, fuzzy.get(0), "已按 " + fuzzy.get(0).getClassName() + " 查询");
        }
        if (fuzzy.size() > 1) {
            return ambiguousClasses(vo, fuzzy);
        }

        if (strictScope && query.length() >= 2) {
            // Offer real same-semester names when a model/user supplies only a
            // fragment. Never silently turn a fragment into a resolved identity.
            List<ClassGroup> fragments = groups.stream()
                    .filter(group -> normalize(group.getClassName()).contains(query))
                    .sorted(Comparator.comparing(ClassGroup::getClassName)).limit(21).toList();
            if (!fragments.isEmpty() && fragments.size() <= 20) {
                ambiguousClasses(vo, fragments);
                vo.setNote("仅匹配到名称片段候选，请使用本学期完整登记名重新查询");
                return vo;
            }
            if (fragments.size() > 20) {
                vo.setStatus("not_found");
                vo.setNote("名称片段匹配超过20个班级，请提供完整登记名");
                return vo;
            }
        }

        vo.setStatus("not_found");
        vo.setNote("未找到班级：" + (name == null ? "" : name.trim()));
        return vo;
    }

    private EntityResolutionVO base(String type, String query) {
        EntityResolutionVO vo = new EntityResolutionVO();
        vo.setType(type);
        vo.setQuery(query == null ? "" : query.trim());
        return vo;
    }

    private EntityResolutionVO resolvedTeacher(EntityResolutionVO vo, String canonicalName, String note) {
        vo.setStatus("resolved");
        vo.setCanonicalName(canonicalName);
        vo.setNote(note);
        return vo;
    }

    private EntityResolutionVO resolvedClass(EntityResolutionVO vo, ClassGroup group, String note) {
        vo.setStatus("resolved");
        vo.setCanonicalName(group.getClassName());
        vo.setNote(note);
        return vo;
    }

    private EntityResolutionVO ambiguousTeachers(EntityResolutionVO vo, List<Teacher> teachers, int distance) {
        vo.setStatus("ambiguous");
        for (Teacher teacher : teachers) {
            vo.getCandidates().add(new EntityCandidateVO(teacher.getName(), null, null, distance));
        }
        vo.setNote("匹配到多位教师，请确认是哪一位");
        return vo;
    }

    private EntityResolutionVO ambiguousClasses(EntityResolutionVO vo, List<ClassGroup> groups) {
        vo.setStatus("ambiguous");
        groups.stream()
                .sorted(Comparator.comparing(ClassGroup::getClassName))
                .forEach(group -> vo.getCandidates().add(new EntityCandidateVO(
                        group.getClassName(),
                        classYearFromName(normalize(group.getClassName())),
                        group.getClassCode(),
                        null
                )));
        vo.setNote("匹配到多个班级，请确认年级或班级全称");
        return vo;
    }

    private Long resolveSemesterId(String semesterCode) {
        if (!StringUtils.hasText(semesterCode)) {
            return null;
        }
        Optional<Semester> semester = semesterRepository.findByCode(semesterCode.trim());
        return semester.map(SemesterAccess::readable).map(Semester::getId).orElseThrow(() -> new BusinessException(4004, "学期不存在"));
    }

    private String applyMajorAliases(String value) {
        String result = value;
        for (Map.Entry<String, String> entry : MAJOR_ALIASES.entrySet()) {
            result = result.replace(entry.getKey(), entry.getValue());
        }
        return result;
    }

    private Integer extractGrade(String value) {
        Matcher matcher = GRADE_4.matcher(value);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        matcher = GRADE_2.matcher(value);
        if (matcher.find()) {
            return 2000 + Integer.parseInt(matcher.group(1));
        }
        matcher = GRADE_PREFIX.matcher(value);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        return null;
    }

    private Integer extractClassNumber(String value) {
        Matcher matcher = CLASS_NO.matcher(value);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        matcher = CLASS_NO_CN.matcher(value);
        if (matcher.find()) {
            return CN_NUMBERS.get(matcher.group(1));
        }
        return null;
    }

    private String extractMajorPrefix(String value) {
        String result = value;
        result = result.replaceAll("^20\\d{2}\\s*级?", "");
        result = result.replaceAll("^\\d{2}\\s*级", "");
        result = result.replaceAll("\\d{1,2}\\s*班$", "");
        result = result.replaceAll("[（(].*?[)）]", "");
        return result.trim();
    }

    private Integer classNumberFromName(String className) {
        Matcher matcher = CLASS_NAME_PARTS.matcher(className);
        if (!matcher.matches()) {
            return null;
        }
        try {
            return Integer.parseInt(matcher.group(3));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private Integer classYearFromName(String className) {
        Matcher matcher = CLASS_NAME_PARTS.matcher(className);
        if (!matcher.matches()) {
            return null;
        }
        try {
            return 2000 + Integer.parseInt(matcher.group(2));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static String classSpelling(String value) {
        return normalizedName(value).replace("(","").replace(")","");
    }

    public static String normalizedName(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .replaceAll("\\s+", "")
                .trim();
    }

    private String normalize(String value) {return normalizedName(value);}

    private int distance(String left, String right) {
        if (left.equals(right)) {
            return 0;
        }
        if (left.isEmpty()) {
            return right.length();
        }
        if (right.isEmpty()) {
            return left.length();
        }
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(
                        Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost
                );
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }

    private record ScoredTeacher(Teacher teacher, int distance) {
    }
}
