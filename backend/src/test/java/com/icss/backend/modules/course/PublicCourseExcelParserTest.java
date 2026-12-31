package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.util.PublicCourseExcelParser;
import java.nio.file.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class PublicCourseExcelParserTest {
    final PublicCourseExcelParser parser=new PublicCourseExcelParser();
    static final String LINE="公共课程★ 地点:教室101 周数:1-16周(3-4节) 教师:张老师";
    XSSFWorkbook book() {
        var b=new XSSFWorkbook(); var s=b.createSheet("总课表");
        var h=s.createRow(0); h.createCell(1).setCellValue("节次"); h.createCell(2).setCellValue("软工261课表");
        var r=s.createRow(1);r.createCell(0).setCellValue("星期一"); r.createCell(1).setCellValue("3-3");r.createCell(2).setCellValue(LINE);
        r=s.createRow(2);r.createCell(1).setCellValue("4-5");r.createCell(2).setCellValue(LINE+"\n另一课程○ 地点:线上 周数:9-16周(5-5节) 教师:李老师");
        return b;
    }
    @Test void deduplicatesRepeatedRowsAndKeepsSeparateEmbeddedEvents() throws Exception {
        try(var b=book()) {
            var rows=parser.parse(b);assertEquals(2,rows.size());
            assertEquals("公共课程",rows.get(0).name()); assertEquals("软工261",rows.get(0).className());
            assertEquals(3,rows.get(0).start()); assertEquals(2,rows.get(0).span()); assertEquals(16,rows.get(0).weekNumbers().size());
            assertEquals("另一课程",rows.get(1).name()); assertEquals(5,rows.get(1).start()); assertEquals(1,rows.get(1).span());
        }
    }
    @Test void filtersByNameAloneAcrossTeachersClassesWeeksAndPositionsAndKeepsOtherLines() throws Exception {
        try(var b=book()) {
            var s=b.getSheetAt(0);
            s.getRow(0).createCell(3).setCellValue("另一班课表");
            s.getRow(1).createCell(3).setCellValue(LINE.replace("张老师","不同教师").replace("1-16周","9-16周"));
            s.getRow(2).createCell(3).setCellValue(LINE.replace("张老师","不同教师").replace("1-16周","9-16周"));
            var parsed=parser.parseWorkbook(b,false,java.util.Set.of("公共课程"));
            assertEquals(1,parsed.entries().size());assertEquals("另一课程",parsed.entries().get(0).name());
            assertEquals(java.util.List.of("软工261","另一班"),parsed.classNames());
            assertEquals(4,parsed.filteredEntries().size());
            assertTrue(parsed.filteredEntries().stream().allMatch(e->e.courseName().equals("公共课程")));
            assertEquals("C2",parsed.filteredEntries().get(0).cell());
        }
    }
    @Test void normalizesFullWidthWhitespaceAndTrailingMarkersOnBothSidesButDoesNotFuzzyMatch() throws Exception {
        try(var b=book()) {
            var s=b.getSheetAt(0);
            for(int row=1;row<=2;row++) s.getRow(row).getCell(2).setCellValue(
                    s.getRow(row).getCell(2).getStringCellValue().replace("公共课程★"," Ｃ＋＋　程序设计 ○ "));
            var parsed=parser.parseWorkbook(b,false,java.util.Set.of("\uFEFFC++ 程序设计★"));
            assertEquals(1,parsed.entries().size());assertEquals(2,parsed.filteredEntries().size());
            assertEquals(2,parser.parseWorkbook(b,false,java.util.Set.of("C++程序")).entries().size());
        }
    }
    @Test void removesKnownProfessionalLinesBeforeTimeTeacherAndCoverageValidation() throws Exception {
        try(var b=book()) {
            var s=b.getSheetAt(0);
            s.getRow(1).getCell(2).setCellValue("公共课程○ 地点:无需校验 周数:未知 教师:");
            s.getRow(2).getCell(2).setCellValue("另一课程○ 地点:线上 周数:9-16周(5-5节) 教师:李老师");
            var parsed=parser.parseWorkbook(b,false,java.util.Set.of("公共课程"));
            assertEquals(1,parsed.entries().size());assertEquals(1,parsed.filteredEntries().size());
            assertThrows(BusinessException.class,()->parser.parseWorkbook(b,false,java.util.Set.of("其他任务")));
        }
    }
    @Test void onlyProfessionalWeekendContentCanBeRemovedWhileRetainedWeekendContentStillFails() throws Exception {
        try(var b=book()) {
            var s=b.getSheetAt(0);var r=s.createRow(3);
            r.createCell(0).setCellValue("星期六");r.createCell(1).setCellValue("3-4");r.createCell(2).setCellValue(LINE);
            assertEquals(1,parser.parseWorkbook(b,false,java.util.Set.of("公共课程")).entries().size());
            assertThrows(BusinessException.class,()->parser.parseWorkbook(b,false,java.util.Set.of("另一课程")));
        }
    }
    @Test void professionalFilteringComposesWithInternationalFilteringAndKeepsEmptyHeaders() throws Exception {
        try(var b=book()) {
            var s=b.getSheetAt(0);s.getRow(0).createCell(3).setCellValue("留学生班课表");
            s.getRow(0).createCell(4).setCellValue("空白班课表");s.getRow(1).createCell(3).setCellValue(LINE);
            s.getRow(2).createCell(3).setCellValue(LINE);
            var parsed=parser.parseWorkbook(b,true,java.util.Set.of("公共课程"));
            assertEquals(1,parsed.entries().size());assertEquals(2,parsed.filteredEntries().size());
            assertEquals(java.util.List.of("软工261","空白班"),parsed.classNames());
            assertEquals(4,parser.parseWorkbook(b,false,java.util.Set.of("公共课程")).filteredEntries().size());
        }
    }
    @Test void allProfessionalInputReportsNoPublicCoursesRatherThanCreatingAnEmptyBatch() throws Exception {
        try(var b=book()) {
            var error=assertThrows(BusinessException.class,()->parser.parseWorkbook(b,false,java.util.Set.of("公共课程","另一课程")));
            assertTrue(error.getMessage().contains("过滤专业课后没有可导入的公共课"));
        }
    }
    @Test void malformedRetainedContentStillFailsAfterOtherProfessionalLinesAreRemoved() throws Exception {
        try(var b=book()) {
            b.getSheetAt(0).getRow(2).getCell(2).setCellValue(LINE+"\n未知课程 地点:线上 周数:错误 教师:李老师");
            assertThrows(BusinessException.class,()->parser.parseWorkbook(b,false,java.util.Set.of("公共课程")));
        }
    }
    @Test void retainsHeaderOnlyClassesWithoutInventingCourses() throws Exception {
        try(var b=book()) {
            b.getSheetAt(0).getRow(0).createCell(3).setCellValue("只有表头班课表");
            var parsed=parser.parseWorkbook(b);
            assertEquals(java.util.List.of("软工261","只有表头班"),parsed.classNames());
            assertEquals(2,parsed.entries().size());
            assertTrue(parsed.entries().stream().noneMatch(e->e.className().equals("只有表头班")));
        }
    }
    @Test void excludesInternationalHeadersAndTheirCoursesWhileKeepingRegularPartOfSharedClass() throws Exception {
        try(var b=book()) {
            var s=b.getSheetAt(0);
            s.getRow(0).createCell(3).setCellValue("计算机留学生20231课表");
            s.getRow(0).createCell(4).setCellValue("留学生空白班课表");
            s.getRow(1).createCell(3).setCellValue(LINE);
            s.getRow(2).createCell(3).setCellValue(LINE);
            var filtered=parser.parseWorkbook(b,true);
            assertEquals(java.util.List.of("软工261"),filtered.classNames());assertEquals(2,filtered.entries().size());
            var all=parser.parseWorkbook(b,false);
            assertEquals(3,all.classNames().size());assertEquals(3,all.entries().size());
            assertTrue(all.entries().stream().anyMatch(e -> e.className().contains("留学生")));
        }
    }
    @Test void ignoresMalformedContentAndFormulasInExcludedColumnsButValidatesRetainedColumns() throws Exception {
        try(var b=book()) {
            var s=b.getSheetAt(0);s.getRow(0).createCell(3).setCellValue("计算机　留 学 生20231课表");
            s.getRow(1).createCell(3).setCellValue("格式不完整的留学生课程");
            s.getRow(2).createCell(3).setCellFormula("1+1");
            assertEquals(2,parser.parseWorkbook(b,true).entries().size());
            assertThrows(BusinessException.class,()->parser.parseWorkbook(b,false));
            s.getRow(1).getCell(2).setCellValue("普通班非法课程");
            assertThrows(BusinessException.class,()->parser.parseWorkbook(b,true));
        }
    }
    @Test void allInternationalInputReportsNothingImportableWithoutPretendingSuccess() throws Exception {
        try(var b=book()) {
            b.getSheetAt(0).getRow(0).getCell(2).setCellValue("留学生班课表");
            var error=assertThrows(BusinessException.class,()->parser.parseWorkbook(b,true));
            assertTrue(error.getMessage().contains("排除留学生班级后没有可导入的公共课"));
            assertEquals(2,parser.parseWorkbook(b,false).entries().size());
        }
    }
    @ParameterizedTest @ValueSource(strings={"missing-position","missing-teacher","bad-weeks","bad-day","incomplete","mismatch","duplicate-class","formula","weekend","merged","missing-header","extra-column"})
    void rejectsAmbiguousOrIncompleteInput(String variant) throws Exception {
        try(var b=book()) {var s=b.getSheetAt(0);var cell=s.getRow(1).getCell(2);
            switch(variant) {
                case "missing-position" -> cell.setCellValue(LINE.replace("(3-4节)",""));
                case "missing-teacher" -> cell.setCellValue(LINE.replace("教师:张老师",""));
                case "bad-weeks" -> cell.setCellValue(LINE.replace("1-16周","16-1周"));
                case "bad-day" -> s.getRow(1).getCell(0).setCellValue("星期八");
                case "incomplete" -> s.getRow(2).getCell(2).setBlank();
                case "mismatch" -> cell.setCellValue(LINE.replace("(3-4节)","(6-7节)"));
                case "duplicate-class" -> s.getRow(0).createCell(3).setCellValue("软工261课表");
                case "formula" -> cell.setCellFormula("1+1");
                case "weekend" -> s.getRow(1).getCell(0).setCellValue("星期六");
                case "merged" -> s.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(1,2,2,2));
                case "missing-header" -> s.getRow(0).getCell(1).setBlank();
                case "extra-column" -> s.getRow(1).createCell(3).setCellValue(LINE);
            }
            assertThrows(BusinessException.class,()->parser.parse(b));
        }
    }
    @Test void suppliedLegacyXlsHasExactCoordinatesFromIndependentReader() throws Exception {
        Path source=Path.of("../../资料/公共课.xls"); Assumptions.assumeTrue(Files.exists(source));
        try(var b=WorkbookFactory.create(Files.newInputStream(source))) {
            var rows=parser.parse(b);
            assertEquals(52,parser.parseWorkbook(b).classNames().size());
            assertEquals(48,parser.parseWorkbook(b,true).classNames().size());
            var filtered=parser.parseWorkbook(b,true);
            assertTrue(filtered.entries().stream().noneMatch(e->e.className().contains("留学生")));
            var oracle=Path.of("../local-acceptance/public-course-import-20261125/reference-events.json");
            if(Files.exists(oracle)) {
                var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
                var expected=mapper.readTree(Files.readString(oracle));
                var actual=rows.stream().map(e -> mapper.valueToTree(java.util.List.of(e.name(),e.teacher(),e.weeks(),e.location(),e.className(),e.day(),e.start(),e.span())))
                        .collect(java.util.stream.Collectors.toSet());
                var wanted=new java.util.HashSet<com.fasterxml.jackson.databind.JsonNode>();expected.forEach(wanted::add);
                assertEquals(wanted,actual,"Every supplied workbook event must match independent source-cell expansion");
                var filteredWanted=new java.util.HashSet<com.fasterxml.jackson.databind.JsonNode>();
                expected.forEach(e -> { if(!e.get(4).asText().contains("留学生")) filteredWanted.add(e); });
                var filteredActual=filtered.entries().stream().map(e -> mapper.valueToTree(java.util.List.of(e.name(),e.teacher(),e.weeks(),e.location(),e.className(),e.day(),e.start(),e.span())))
                        .collect(java.util.stream.Collectors.toSet());
                assertEquals(filteredWanted,filteredActual,"Filtering must preserve every retained source event exactly");
            }
            assertFalse(rows.isEmpty());
            var first=rows.stream().filter(e->e.className().equals("地信261") && e.day()==1 && e.start()==3).findFirst().orElseThrow();
            assertEquals("学术英语读写",first.name());assertEquals("测甲甲",first.teacher());assertEquals(2,first.span());
            assertTrue(rows.stream().noneMatch(e->e.name().matches(".*[★○]$")));
        }
    }
}
