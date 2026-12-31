package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import java.nio.file.*;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;

class CourseTaskHoursImportTest {
    private final CourseTaskExcelParser parser = new CourseTaskExcelParser();

    private LinkedHashMap<String,String> data(String section, String hours) {
        var data = new LinkedHashMap<String,String>();
        data.put("课程名称", "网络工程"); data.put("课程代码", "NET");
        data.put("教学班", section); data.put("教学班组成", "甲班;乙班");
        data.put("教师", "教师甲"); data.put("起始结束周", "1-16周");
        data.put("任务总学时", hours); data.put("课程总学时", "64");
        data.put("校区名称", "仓前");
        return data;
    }

    @ParameterizedTest @CsvSource({"NET-01,32,2", "NET-01A,16,1", "NET-01A,40,3"})
    void taskHours_shouldControlBothTypesAndOverrideLegacyComponents(String section, String hours, int expected) throws Exception {
        var data = data(section, hours);
        data.put("课程理论总学时", "48"); data.put("课程实践总学时", "48");
        for (boolean xls : List.of(true, false)) {
            var headers = new ArrayList<>(data.keySet()); Collections.shuffle(headers, new Random(17));
            try (var book = CourseImportCompatibilityTest.book(xls, headers, data, 2)) {
                var row = parser.parse(book).get(0);
                assertEquals(expected, row.getLessonCount()); assertEquals(64, row.getTotalHours());
                assertEquals(section.endsWith("A"), TheoryLabBindingSupport.isExperimental(row.getTeachingClass()));
                assertEquals("仓前", row.getCampus(), "校区名称 is not a campus field; use the class-year default");
                assertNull(parser.parse(book, true, false).rows().get(0).getCampus());
                assertEquals("教师甲", row.getTeacherName());
            }
        }
    }

    @Test void taskOnlyHeaderAndFormula_shouldBeSupportedAndUseActualWeeks() throws Exception {
        var data = data("NET-01A", "32"); data.remove("课程总学时"); data.put("起始结束周", "1-15周(单)");
        var headers = new ArrayList<>(data.keySet());
        try (var book = CourseImportCompatibilityTest.book(false, headers, data, 0)) {
            book.getSheetAt(0).getRow(1).getCell(headers.indexOf("任务总学时")).setCellFormula("16*2");
            var row = parser.parse(book).get(0);
            assertEquals(4, row.getLessonCount()); assertEquals(32, row.getTotalHours());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"", "0", "-1", "1.5", "bad", "100001"})
    void presentTaskHours_shouldNeverFallBackToCourseTotal(String hours) throws Exception {
        var data = data("NET-01A", hours);
        try (var book = CourseImportCompatibilityTest.book(false, new ArrayList<>(data.keySet()), data, 0)) {
            String message = assertThrows(BusinessException.class, () -> parser.parse(book)).getMessage();
            assertTrue(message.contains("第2行")); assertTrue(message.contains("任务总学时"));
        }
    }

    @Test void internationalComposition_shouldSkipWholeRowBeforeOtherValidationAndCanBeDisabled() throws Exception {
        var data = data("NET-01", "32");
        try (var book = CourseImportCompatibilityTest.book(false, new ArrayList<>(data.keySet()), data, 0)) {
            var sheet = book.getSheetAt(0); var headers = new ArrayList<>(data.keySet());
            var excluded = sheet.createRow(2);
            excluded.createCell(headers.indexOf("教学班组成")).setCellValue("甲班;计算机留学生20241");
            excluded.createCell(headers.indexOf("任务总学时")).setCellFormula("1/0");
            var parsed = parser.parse(book, true);
            assertEquals(2, parsed.totalRows()); assertEquals(1, parsed.excludedRows()); assertEquals(1, parsed.rows().size());
            assertThrows(BusinessException.class, () -> parser.parse(book, false));
        }
        data.put("教学班组成", "甲班;计算机留学生20241");
        try (var book = CourseImportCompatibilityTest.book(false, new ArrayList<>(data.keySet()), data, 0)) {
            assertTrue(assertThrows(BusinessException.class, () -> parser.parse(book)).getMessage().contains("未修改原课程表"));
            assertEquals(List.of("甲班", "计算机留学生20241"), parser.parse(book, false).rows().get(0).getClassGroups());
        }
    }

    @Test
    void demoWorkbookContainsTheoryLabAndImportedPosition() throws Exception {
        Path source = Path.of("../examples/demo-course-tasks.xlsx");
        try (var book = WorkbookFactory.create(source.toFile(), null, true)) {
            var result = parser.parse(book, true);
            assertEquals(8, result.rows().size());
            var theory = result.rows().get(0);
            var experiment = result.rows().get(1);
            assertEquals("DEMO-101", theory.getSubjectCode());
            assertEquals(List.of("演示软件291"), theory.getClassGroups());
            assertEquals(2, theory.getLessonCount());
            assertEquals(theory.getSubjectCode(), experiment.getSubjectCode());
            assertTrue(TheoryLabBindingSupport.isExperimental(experiment.getTeachingClass()));
            assertEquals(1, experiment.getLessonCount());
            assertEquals("星期二第3-4节{1-16周}", result.rows().get(2).getTaskTimeText());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ICSS_PRIVATE_COURSE_TASK_WORKBOOK", matches = ".+")
    void suppliedWorkbook_shouldMatchEverySourceColumnAndGeneratedLessonWithSwitchOnAndOff() throws Exception {
        Path source = Path.of(System.getenv("ICSS_PRIVATE_COURSE_TASK_WORKBOOK"));
        assertTrue(Files.isRegularFile(source), "The requested acceptance source must exist");
        try (var book = WorkbookFactory.create(source.toFile(), null, true)) {
            var formatter = new DataFormatter(Locale.ROOT);
            for (boolean enabled : List.of(true, false)) {
                var result = parser.parse(book, enabled); int next = 0; int labs = 0;
                var unfilled = parser.parse(book, enabled, false);
                assertEquals(329, result.totalRows()); assertEquals(enabled ? 23 : 0, result.excludedRows());
                assertEquals(enabled ? 306 : 329, result.rows().size());
                for (int i = 1; i <= book.getSheetAt(0).getLastRowNum(); i++) {
                    Row sourceRow = book.getSheetAt(0).getRow(i);
                    String classes = formatter.formatCellValue(sourceRow.getCell(19));
                    if (enabled && classes.contains("留学生")) continue;
                    var row = result.rows().get(next++);
                    assertEquals(formatter.formatCellValue(sourceRow.getCell(1)), row.getTeachingClass());
                    assertEquals(formatter.formatCellValue(sourceRow.getCell(2)), row.getSubjectCode());
                    assertEquals(formatter.formatCellValue(sourceRow.getCell(3)), row.getCourseName());
                    assertEquals(formatter.formatCellValue(sourceRow.getCell(10)), row.getTeacherName());
                    assertEquals(Arrays.stream(classes.split("[;；,，、/\\s]+")).distinct().toList(), row.getClassGroups());
                    assertEquals(formatter.formatCellValue(sourceRow.getCell(29)), row.getWeeksText());
                    assertEquals(Integer.parseInt(formatter.formatCellValue(sourceRow.getCell(39))), row.getTotalHours());
                    int hours = Integer.parseInt(formatter.formatCellValue(sourceRow.getCell(38)));
                    String[] range = row.getWeeksText().replace("周", "").split("-");
                    int weekCount = range.length == 1 ? 1 : Integer.parseInt(range[1]) - Integer.parseInt(range[0]) + 1;
                    int units = Math.max(1, (int) Math.round((double) hours / weekCount));
                    assertEquals(units, row.getLessonCount(), "source row " + (i + 1));
                    assertEquals(classes.contains("26") ? "下沙" : "仓前", row.getCampus(), "source row " + (i + 1));
                    assertNull(unfilled.rows().get(next - 1).getCampus());
                    Course course = new Course(); course.setTeachingClass(row.getTeachingClass());
                    course.setDefaultLessonCount(row.getLessonCount());
                    boolean lab = row.getTeachingClass().endsWith("A");
                    assertEquals(lab, TheoryLabBindingSupport.isExperimental(course)); if (lab) labs++;
                    TeachingTask task = new TeachingTask(); task.setCourse(course);
                    assertEquals(units, new LessonGenerator().generateForTask(task).get(0).getSpanUnits());
                }
                assertEquals(result.rows().size(), next); assertTrue(labs > 0);
            }
        }
    }
}
