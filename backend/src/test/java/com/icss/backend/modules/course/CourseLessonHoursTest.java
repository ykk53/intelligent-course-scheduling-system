package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.dto.CourseVO;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CourseLessonHoursTest {
    private final CourseTaskExcelParser parser = new CourseTaskExcelParser();

    private Map<String,String> data(String section, String theory, String experiment, String practice, String weeks) {
        var values = new LinkedHashMap<String,String>();
        values.put("课程名称", "网络工程"); values.put("教学班组成", "甲班;乙班");
        values.put("课程代码", "NET"); values.put("教学班", section); values.put("教师姓名", "教师甲");
        values.put("课程总学时", "48"); values.put("课程理论总学时", theory);
        values.put("课程实验总学时", experiment); values.put("课程实践总学时", practice);
        values.put("周次", weeks);
        return values;
    }

    @ParameterizedTest
    @CsvSource(value = {
        "NET-01|16||32|1-16周|1", "NET-01A|16||32|1-16周|2",
        "NET-01|32|16||1-16周|2", "NET-01A|32|16||1-16周|1",
        "NET-01A|16|8|24|1-16周|2", "NET-01A|16||24|1-16周|2",
        "NET-01A|16||23|1-16周|1", "NET-01A|48|0|0|1-16周|1",
        "NET-01|0|16|32|1-16周|1", "NET-01A|16||32|1-15周(单)|4",
        "NET-01A|16||32|2-16周(双)|4", "NET-01|16|16|16|1-4,3-6|3",
        "NET-01A|16||32|16周|32", "NET-01A|16|||1-16周|1",
        "NET-01|48|||1-16周|3", "NET-01| |16|32|1-16周|1"
    }, delimiter = '|', nullValues = {})
    void componentHours_shouldSelectByTeachingClassAndCountActualWeeks(String section, String theory,
            String experiment, String practice, String weeks, int expected) throws Exception {
        var values = data(section, Objects.requireNonNullElse(theory, ""),
                Objects.requireNonNullElse(experiment, ""), Objects.requireNonNullElse(practice, ""), weeks);
        for (boolean xls : List.of(true, false)) {
            var headers = new ArrayList<>(values.keySet()); Collections.shuffle(headers, new Random(20261029));
            try (var book = CourseImportCompatibilityTest.book(xls, headers, values, 2)) {
                var row = parser.parse(book).get(0);
                assertEquals(expected, row.getLessonCount());
                assertEquals(48, row.getTotalHours(), "source total must remain unchanged");
            }
        }
    }

    @ParameterizedTest @ValueSource(strings = {"NET-01", "NET-01A"})
    void legacyTotalHours_shouldIgnorePlanHoursAndNeverDivideThemByComponent(String section) throws Exception {
        var values = data(section, "16", "16", "16", "1-16周");
        values.remove("课程总学时"); values.remove("课程理论总学时");
        values.remove("课程实验总学时"); values.remove("课程实践总学时");
        values.put("总学时", section.endsWith("A") ? "16" : "32"); values.put("计划总学时", "48");
        try (var book = CourseImportCompatibilityTest.book(false, new ArrayList<>(values.keySet()), values, 0)) {
            assertEquals(section.endsWith("A") ? 1 : 2, parser.parse(book).get(0).getLessonCount());
        }
    }

    @Test void combinedLabColumn_shouldReplaceSeparateColumnsAndEvaluateFormulas() throws Exception {
        var values = data("NET-01A", "16", "", "", "1-16周");
        values.remove("课程实验总学时"); values.remove("课程实践总学时"); values.put("课程实验/实践总学时", "32");
        var headers = new ArrayList<>(values.keySet());
        try (var book = CourseImportCompatibilityTest.book(false, headers, values, 0)) {
            var cell = book.getSheetAt(0).getRow(1).getCell(headers.indexOf("课程实验/实践总学时"));
            cell.setCellFormula("8+24"); assertEquals(2, parser.parse(book).get(0).getLessonCount());
            cell.setCellFormula("1/0"); assertTrue(assertThrows(BusinessException.class, () -> parser.parse(book)).getMessage().contains("公式错误"));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"-1", "1.5", "100001", "bad"})
    void invalidComponentHours_shouldNameFieldAndRowBeforeImport(String value) throws Exception {
        var values = data("NET-01A", "16", "", value, "1-16周");
        try (var book = CourseImportCompatibilityTest.book(false, new ArrayList<>(values.keySet()), values, 0)) {
            String message = assertThrows(BusinessException.class, () -> parser.parse(book)).getMessage();
            assertTrue(message.contains("第2行")); assertTrue(message.contains("课程实践总学时"));
        }
    }

    @Test void incompleteOrAmbiguousComponentHeaders_shouldRejectInsteadOfUsingAggregate() throws Exception {
        var values = data("NET-01A", "16", "", "32", "1-16周");
        for (List<String> remove : List.of(List.of("课程理论总学时"), List.of("课程实验总学时", "课程实践总学时"))) {
            var headers = new ArrayList<>(values.keySet()); headers.removeAll(remove);
            try (var book = CourseImportCompatibilityTest.book(false, headers, values, 0)) {
                assertTrue(assertThrows(BusinessException.class, () -> parser.parse(book)).getMessage().contains("分项学时"));
            }
        }
        values.put("课程实验/实践总学时", "32");
        try (var book = CourseImportCompatibilityTest.book(false, new ArrayList<>(values.keySet()), values, 0)) {
            assertTrue(assertThrows(BusinessException.class, () -> parser.parse(book)).getMessage().contains("不能"));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"2025-2026-2", "2026-2027-1"})
    void actualWorkbooks_shouldMatchEverySourceRowAndSolverBlock(String semester) throws Exception {
        Path source = Path.of("../../资料/信息学院" + semester + "学期教学任务.xlsx");
        Assumptions.assumeTrue(Files.isRegularFile(source));
        try (var book = WorkbookFactory.create(source.toFile(), null, true)) {
            var rows = parser.parse(book, false).rows(); assertEquals(semester.startsWith("2025") ? 365 : 395, rows.size());
            boolean split = semester.startsWith("2026"); var formatter = new DataFormatter(Locale.ROOT);
            for (int i = 0; i < rows.size(); i++) {
                var sourceRow = book.getSheetAt(0).getRow(i + 1); var parsed = rows.get(i);
                int total = hours(sourceRow, split ? 7 : 12, formatter);
                boolean lab = formatter.formatCellValue(sourceRow.getCell(split ? 17 : 9)).endsWith("A");
                int selected = split ? lab ? hours(sourceRow, 9, formatter) + hours(sourceRow, 10, formatter)
                        : hours(sourceRow, 8, formatter) : total;
                int weeks = sourceWeekCount(parsed.getWeeksText());
                int expected = Math.max(1, (int) Math.round((double) selected / weeks));
                assertEquals(total, parsed.getTotalHours()); assertEquals(expected, parsed.getLessonCount(), "source row " + (i + 2));
                Course course = new Course(); course.setTeachingClass(parsed.getTeachingClass());
                course.setTotalHours(parsed.getTotalHours()); course.setDefaultLessonCount(parsed.getLessonCount());
                assertEquals(lab, TheoryLabBindingSupport.isExperimental(course));
                assertEquals(expected, TheoryLabBindingSupport.units(course));
                var task = new TeachingTask(); task.setCourse(course);
                assertEquals(expected, new LessonGenerator().generateForTask(task).get(0).getSpanUnits());
            }
        }
    }

    @Test void persistencePreviewAndBinding_shouldUseOneTheoryAndTwoPracticeUnits() throws Exception {
        var rows = new ArrayList<CourseTaskExcelParser.ParsedCourseTaskRow>();
        for (String section : List.of("NET-01", "NET-01A")) {
            var values = data(section, "16", "", "32", "1-16周");
            try (var book = CourseImportCompatibilityTest.book(false, new ArrayList<>(values.keySet()), values, 0)) {
                rows.add(parser.parse(book).get(0));
            }
        }
        var fixture = new CourseCreateServiceTest(); fixture.fixture();
        ReflectionTestUtils.setField(fixture.service, "entityManager", mock(EntityManager.class));
        ReflectionTestUtils.invokeMethod(fixture.service, "replaceSemesterCourses", 7L, rows);
        var capture = ArgumentCaptor.forClass(Course.class); verify(fixture.courses, times(2)).save(capture.capture());
        var courses = capture.getAllValues();
        assertEquals(List.of(1, 2), courses.stream().map(Course::getDefaultLessonCount).toList());
        for (int i = 0; i < courses.size(); i++) {
            CourseVO preview = ReflectionTestUtils.invokeMethod(fixture.service, "toVO", courses.get(i), List.of("甲班", "乙班"));
            assertNotNull(preview); assertEquals(i == 1, preview.isExperimental()); assertEquals(i + 1, preview.getLessonCount());
        }
        var pair = TheoryLabBindingSupport.pairs(courses).get(0);
        assertEquals(1, pair.theoryUnits()); assertEquals(2, pair.labUnits()); assertEquals(3, pair.totalUnits());
        assertTrue(pair.bound());
    }

    private int hours(Row row, int column, DataFormatter formatter) {
        String value = formatter.formatCellValue(row.getCell(column));
        return value.isBlank() ? 0 : Integer.parseInt(value);
    }

    private int sourceWeekCount(String weeks) {
        Set<Integer> active = new HashSet<>();
        for (String part : weeks.split("[,，、]")) {
            var numbers = java.util.regex.Pattern.compile("[0-9]+").matcher(part);
            assertTrue(numbers.find(), "source week format: " + weeks);
            int start = Integer.parseInt(numbers.group());
            int end = numbers.find() ? Integer.parseInt(numbers.group()) : start;
            for (int week = start; week <= end; week++) {
                if (part.contains("单") && week % 2 == 0 || part.contains("双") && week % 2 != 0) continue;
                active.add(week);
            }
        }
        return active.size();
    }
}
