package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import java.util.*;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;

class CourseCampusImportTest {
    @Test void xlsAndXlsx_shouldParseOptionalCampusAtAnyHeaderPosition() throws Exception {
        for (Workbook book : List.of(new HSSFWorkbook(), new XSSFWorkbook())) try (book) {
            var sheet = book.createSheet(); var header = sheet.createRow(0);
            String[] names = {"上课校区", "课程名称", "教师姓名", "课程代码", "教学班", "教学班组成", "总学时", "教学班编号", "周次"};
            for (int i=0;i<names.length;i++) header.createCell(i).setCellValue(names[i]);
            for (int i=1;i<=3;i++) {
                var row = sheet.createRow(i);
                String[] values = {i==1?" 下 沙 校区 ":i==2?"仓前":"", "地理信息系统", "教师甲", "GIS", "SECTION", "甲班;乙班", "32", "ID", "1-16"};
                for (int j=0;j<values.length;j++) row.createCell(j).setCellValue(values[j]);
            }
            var rows = new CourseTaskExcelParser().parse(book);
            assertEquals(3,rows.size());assertEquals("下沙",rows.get(0).getCampus());
            assertEquals("仓前",rows.get(1).getCampus());assertNull(rows.get(2).getCampus());
            assertEquals("教师甲",rows.get(0).getTeacherName());assertEquals(2,rows.get(0).getLessonCount());
            assertEquals(List.of("甲班","乙班"),rows.get(0).getClassGroups());
        }
    }
    @Test void legacySheetWithoutCampus_shouldInferInsteadOfReadingUnlabelledCampusLikeText() throws Exception {
        try(var book = legacy()) {
            book.getSheetAt(0).getRow(1).createCell(17).setCellValue("下沙");
            var row = new CourseTaskExcelParser().parse(book).get(0);
            assertEquals("仓前",row.getCampus());assertEquals("地理信息系统",row.getCourseName());
            assertNull(new CourseTaskExcelParser().parse(book, true, false).rows().get(0).getCampus());
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "软工261,下沙", "计算机师范262,下沙", "26级软工1班,下沙", "软工２６１,下沙", "软工20261,下沙",
            "软工251;软工261,下沙", "软工261;软工252,下沙", "软工251,仓前", "软工241,仓前",
            "软工226,仓前", "软工20241,仓前", "甲班,仓前"})
    void missingCampusColumn_shouldInferFromClassYearAndRespectOff(String classes, String expected) throws Exception {
        for (boolean xls : List.of(true, false)) try (Workbook book = xls ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = book.createSheet(); CourseImportTestSupport.header(sheet.createRow(0));
            var row = sheet.createRow(1);
            row.createCell(7).setCellValue("CODE26"); row.createCell(8).setCellValue("课程26");
            row.createCell(9).setCellValue("SECTION26A"); row.createCell(10).setCellValue(classes);
            row.createCell(12).setCellValue(32);
            var parser = new CourseTaskExcelParser();
            assertEquals(expected, parser.parse(book).get(0).getCampus());
            assertNull(parser.parse(book, true, false).rows().get(0).getCampus());
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "软工271,下沙", "27级软工1班,下沙", "软工20271,下沙", "软工２７１,下沙",
            "软工251;软工271,下沙", "软工261,仓前", "软工271;软工261,下沙", "软工226,仓前", "甲班,仓前"})
    void configuredGrade_shouldDriveInference(String classes, String expected) throws Exception {
        try (var book = legacy()) {
            book.getSheetAt(0).getRow(1).getCell(10).setCellValue(classes);
            assertEquals(expected, new CourseTaskExcelParser().parse(book, true, true, "27").rows().get(0).getCampus());
        }
    }
    @Test void configuredGrade_shouldAcceptFullYearBlankFallbackAndRejectInvalidValues() throws Exception {
        try (var book = legacy()) {
            var cell = book.getSheetAt(0).getRow(1).getCell(10);
            cell.setCellValue("2027级软工1班");
            assertEquals("下沙", new CourseTaskExcelParser().parse(book, true, true, "2027").rows().get(0).getCampus());
            cell.setCellValue("软工261");
            for (String grade : Arrays.asList(null, "  ")) {
                assertEquals("下沙", new CourseTaskExcelParser().parse(book, true, true, grade).rows().get(0).getCampus());
            }
            for (String grade : List.of("2", "27年", "20277", "二十七")) {
                var error = assertThrows(BusinessException.class,
                        () -> new CourseTaskExcelParser().parse(book, true, true, grade));
                assertTrue(error.getMessage().contains("年级须为2位或4位数字"));
            }
        }
    }
    @Test void existingCampusColumn_shouldPreserveExplicitCampusAndBlankRegardlessOfSwitch() throws Exception {
        try (var book = legacy()) {
            var sheet = book.getSheetAt(0); sheet.getRow(0).createCell(17).setCellValue("校区");
            sheet.getRow(1).getCell(10).setCellValue("软工261");
            for (boolean enabled : List.of(true, false)) {
                sheet.getRow(1).createCell(17).setCellValue("仓前");
                assertEquals("仓前", new CourseTaskExcelParser().parse(book, true, enabled).rows().get(0).getCampus());
                sheet.getRow(1).getCell(17).setCellValue("");
                assertNull(new CourseTaskExcelParser().parse(book, true, enabled).rows().get(0).getCampus());
                sheet.getRow(1).getCell(17).setCellValue("未知");
                assertThrows(BusinessException.class, () -> new CourseTaskExcelParser().parse(book, true, enabled));
            }
        }
    }
    @Test void invalidOrAmbiguousCampus_shouldReportValidationError() throws Exception {
        try(var book = legacy()) {
            book.getSheetAt(0).getRow(0).createCell(17).setCellValue("校区");
            book.getSheetAt(0).getRow(1).createCell(17).setCellValue("未知校区");
            var error = assertThrows(BusinessException.class,()->new CourseTaskExcelParser().parse(book));
            assertTrue(error.getMessage().contains("第2行校区无效"));
            book.getSheetAt(0).getRow(0).createCell(18).setCellValue("开课校区");
            assertThrows(BusinessException.class,()->new CourseTaskExcelParser().parse(book));
        }
    }
    @Test void mergedImports_shouldKeepDifferentCampusesAndPreserveCampusInCoursesAndPreview() throws Exception {
        var fixture = new CourseCreateServiceTest();fixture.fixture();
        try(var book = legacy()) {
            var sheet=book.getSheetAt(0);sheet.getRow(0).createCell(17).setCellValue("校区");
            sheet.getRow(1).createCell(17).setCellValue("下沙");
            var a=new CourseTaskExcelParser().parse(book).get(0);
            sheet.getRow(1).getCell(17).setCellValue("仓前");
            var b=new CourseTaskExcelParser().parse(book).get(0);
            List<?> merged=ReflectionTestUtils.invokeMethod(fixture.service,"mergeDuplicateRows",List.of(a,b,a));
            assertNotNull(merged);assertEquals(2,merged.size());
            var first=(CourseTaskExcelParser.ParsedCourseTaskRow)merged.get(0);
            var second=(CourseTaskExcelParser.ParsedCourseTaskRow)merged.get(1);
            assertEquals("下沙",first.getCampus());assertEquals("仓前",second.getCampus());
            jakarta.persistence.EntityManager em=org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class);
            ReflectionTestUtils.setField(fixture.service,"entityManager",em);
            ReflectionTestUtils.invokeMethod(fixture.service,"replaceSemesterCourses",7L,List.of(first,second));
            var capture=org.mockito.ArgumentCaptor.forClass(Course.class);
            org.mockito.Mockito.verify(fixture.courses,org.mockito.Mockito.times(2)).save(capture.capture());
            assertEquals(List.of("下沙","仓前"),capture.getAllValues().stream().map(Course::getCampus).toList());
            com.icss.backend.modules.course.dto.CourseVO preview=ReflectionTestUtils.invokeMethod(fixture.service,"toVO",capture.getAllValues().get(1),List.of("甲班"));
            assertNotNull(preview);assertEquals("仓前",preview.getCampus());
        }
    }
    private XSSFWorkbook legacy() {
        var book=new XSSFWorkbook();var sheet=book.createSheet();com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));var row=sheet.createRow(1);
        row.createCell(4).setCellValue("教师甲");row.createCell(7).setCellValue("GIS");
        row.createCell(8).setCellValue("地理信息系统");row.createCell(9).setCellValue("SECTION");
        row.createCell(10).setCellValue("甲班");row.createCell(12).setCellValue(32);row.createCell(16).setCellValue("1-16");
        return book;
    }
}
