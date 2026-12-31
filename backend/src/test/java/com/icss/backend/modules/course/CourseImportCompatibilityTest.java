package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import java.nio.file.*;
import java.util.*;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;

class CourseImportCompatibilityTest {
    private final CourseTaskExcelParser parser=new CourseTaskExcelParser();
    private static final List<String> MINIMUM=List.of("课程名称","教学班组成","总学时","课程代码","教学班");
    private static final Map<String,String> DATA=Map.of("课程名称","数据库原理","教学班组成","甲班;乙班","总学时","32",
            "教师姓名","教师甲","课程代码","DB01","周次","1-16周","教学班","SECTION","教学班编号","ID","校区","仓前");

    static Workbook book(boolean xls,List<String> headers,Map<String,String> values,int titleRows) {
        Workbook book=xls?new HSSFWorkbook():new XSSFWorkbook();var sheet=book.createSheet("教学任务");
        for(int i=0;i<titleRows;i++) sheet.createRow(i).createCell(0).setCellValue("信息学院教学任务");
        var header=sheet.createRow(titleRows);var row=sheet.createRow(titleRows+1);
        for(int i=0;i<headers.size();i++) {String key=headers.get(i);header.createCell(i).setCellValue(key);row.createCell(i).setCellValue(values.getOrDefault(key,"额外内容"));}
        return book;
    }
    @ParameterizedTest @ValueSource(longs={20261028,20261029,20261030,20261031})
    void randomizedDailyLayouts_shouldRemainIdenticalAcrossFourRounds(long seed) throws Exception {
        Random random=new Random(seed);
        for(int iteration=0;iteration<25;iteration++) {
            var keys=new ArrayList<>(DATA.keySet());keys.addAll(List.of("学年","课程性质","课程周学时","无关列"));Collections.shuffle(keys,random);
            try(var book=book(iteration%2==0,keys,DATA,iteration%4)) {
                var result=parser.parse(book);assertEquals(1,result.size());var row=result.get(0);
                assertEquals("数据库原理",row.getCourseName());assertEquals("教师甲",row.getTeacherName());assertEquals("DB01",row.getSubjectCode());
                assertEquals(List.of("甲班","乙班"),row.getClassGroups());assertEquals(32,row.getTotalHours());
                assertEquals(2,row.getLessonCount());assertEquals("仓前",row.getCampus());assertEquals("SECTION",row.getTeachingClass());
            }
        }
    }
    @ParameterizedTest @ValueSource(strings={"课程名称","教学班组成","总学时","课程代码","教学班"})
    void missingRequiredColumn_shouldNameTheMissingField(String field) throws Exception {
        var keys=new ArrayList<>(DATA.keySet());keys.remove(field);
        try(var book=book(false,keys,DATA,0)) {assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains(field));}
    }
    @ParameterizedTest @ValueSource(strings={"课程名称","教学班组成","总学时","课程代码","教学班"})
    void blankRequiredCell_shouldRejectEntireFileWithExactRow(String field) throws Exception {
        var data=new HashMap<>(DATA);data.put(field,"");
        try(var book=book(false,new ArrayList<>(DATA.keySet()),data,2)) {
            var error=assertThrows(BusinessException.class,()->parser.parse(book));assertTrue(error.getMessage().contains("第4行"));assertTrue(error.getMessage().contains(field));
        }
    }
    @Test void minimumColumns_shouldUseExplicitDefaultsAndNotInventASharedTeacher() throws Exception {
        try(var book=book(false,List.of("总学时","课程代码","课程名称","教学班","教学班组成"),DATA,0)) {
            var row=parser.parse(book).get(0);assertEquals("",row.getTeacherName());assertEquals("仓前",row.getCampus());assertEquals("1-16",row.getWeeksText());
            assertEquals(2,row.getLessonCount());assertEquals("DB01",row.getSubjectCode());assertEquals("SECTION",row.getTeachingClass());
            var course=new com.icss.backend.modules.course.entity.Course();course.setTeacherName(row.getTeacherName());course.setDefaultLessonCount(row.getLessonCount());
            var teacher=new Teacher();teacher.setId(1L);teacher.setName("unknown");var task=new TeachingTask();task.setTeacher(teacher);task.setCourse(course);
            assertNull(new LessonGenerator().generateForTask(task).get(0).getTeacherId());
        }
    }
    @Test void aliasesUnicodeMarkersAndFormulaHours_shouldWorkWithoutReadingUnrelatedFormulas() throws Exception {
        try(var book=book(false,List.of("\uFEFF课程名称 *","行政班","课程总学时","教师名称","起始结束周","无关公式","课程编码","教学班名称"),Map.of(
                "\uFEFF课程名称 *","数据库原理","行政班","甲班，乙班","教师名称","教师甲","起始结束周","1－16周","课程编码","DB01","教学班名称","SECTION"),0)) {
            var data=book.getSheetAt(0).getRow(1);data.getCell(2).setCellFormula("16*2");data.getCell(5).setCellFormula("1/0");
            var row=parser.parse(book).get(0);assertEquals(32,row.getTotalHours());assertEquals(2,row.getLessonCount());assertEquals("教师甲",row.getTeacherName());
            data.getCell(2).setCellFormula("1/0");assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("公式错误"));
        }
    }
    @Test void numericHours_shouldUseTheNumberDespiteDisplayFormatting() throws Exception {
        try(var book=book(false,MINIMUM,DATA,0)) {
            var cell=book.getSheetAt(0).getRow(1).getCell(2);cell.setCellValue(3200);
            var style=book.createCellStyle();style.setDataFormat(book.createDataFormat().getFormat("#,##0"));cell.setCellStyle(style);
            assertEquals(3200,parser.parse(book).get(0).getTotalHours());
            style.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd"));
            assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("不能填写日期"));
        }
    }
    @Test void duplicateAliases_shouldRejectButDuplicateUnrelatedColumnsShouldBeIgnored() throws Exception {
        try(var book=book(false,List.of("课程名称","课程名","教学班组成","总学时","课程代码","教学班"),DATA,0)) {assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("重复"));}
        try(var book=book(false,List.of("课程名称","教学班组成","总学时","课程代码","教学班","备注","备注"),DATA,0)) {assertEquals(1,parser.parse(book).size());}
    }
    @Test void headerLocation_shouldIncludeRow30AndRejectRow31() throws Exception {
        try(var book=book(false,MINIMUM,DATA,29)) {assertEquals(1,parser.parse(book).size());}
        try(var book=book(false,MINIMUM,DATA,30)) {assertThrows(BusinessException.class,()->parser.parse(book));}
    }
    @Test void oldPositionsWithoutHeaders_shouldNeverActAsFallback() throws Exception {
        try(var book=new XSSFWorkbook()) {
            var sheet=book.createSheet();sheet.createRow(0);var row=sheet.createRow(1);
            row.createCell(8).setCellValue("课程A");row.createCell(10).setCellValue("班级A");row.createCell(12).setCellValue(32);
            assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("表头"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"0","-1","3.5","abc32","100001","99999999999999999999","32+16","32*"})
    void invalidHours_shouldNeverBecomeDefaultHours(String hours) throws Exception {
        var data=new HashMap<>(DATA);data.put("总学时",hours);
        try(var book=book(false,MINIMUM,data,0)) {assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("总学时"));}
    }
    @ParameterizedTest @CsvSource({"16周,32","1-16周,2","1～16周,2","1—16周,2","1-15周(单),4","2-16周(双),4","'1-4,3-6',5","'1,3,5周',11"})
    void validWeeks_shouldPreserveSingleWeekAndDeduplicateOverlappingRanges(String weeks,int units) throws Exception {
        var data=new HashMap<>(DATA);data.put("周次",weeks);
        try(var book=book(false,new ArrayList<>(DATA.keySet()),data,0)) {assertEquals(units,parser.parse(book).get(0).getLessonCount());}
    }
    @ParameterizedTest @ValueSource(strings={"0-16","16-1","bad","1-16abc","1,","999999999999999"})
    void invalidWeeks_shouldReportRowInsteadOfChangingDuration(String weeks) throws Exception {
        var data=new HashMap<>(DATA);data.put("周次",weeks);
        try(var book=book(false,new ArrayList<>(DATA.keySet()),data,0)) {assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("第2行"));}
    }
    @Test void emptyRowsCoverSheetAndTwoTaskSheets_shouldBeHandledExplicitly() throws Exception {
        try(var book=book(false,MINIMUM,DATA,0)) {
            book.createSheet("说明").createRow(0).createCell(0).setCellValue("文件说明");book.setSheetOrder("说明",0);
            book.getSheet("教学任务").createRow(2).createCell(0).setCellValue(" ");assertEquals(1,parser.parse(book).size());
            book.cloneSheet(1);assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("多张"));
        }
    }
    @Test void previousSemesterWorkbook_shouldStillPreserveEveryTeacher() throws Exception {
        Path path=Path.of("../../资料/信息学院2025-2026-2学期教学任务.xlsx");Assumptions.assumeTrue(Files.isRegularFile(path));
        try(var book=WorkbookFactory.create(path.toFile(),null,true)) {
            var rows=parser.parse(book, false).rows();assertEquals(365,rows.size());var formatter=new DataFormatter(Locale.ROOT);
            for(int i=0;i<rows.size();i++) assertEquals(formatter.formatCellValue(book.getSheetAt(0).getRow(i+1).getCell(4)),rows.get(i).getTeacherName());
        }
    }
    @Test void sourceLengthsAndLongGeneratedCodes_shouldFailClearlyOrStayUnique() throws Exception {
        var values=new HashMap<>(DATA);values.put("课程名称","名".repeat(201));
        try(var book=book(false,new ArrayList<>(DATA.keySet()),values,0)) {assertTrue(assertThrows(BusinessException.class,()->parser.parse(book)).getMessage().contains("最多200"));}
        values.put("课程名称","正常课程");values.put("教学班编号","SOURCE".repeat(40));
        try(var book=book(false,new ArrayList<>(DATA.keySet()),values,0)) {
            var row=parser.parse(book).get(0);assertTrue(row.getCourseCode().length()<=50);assertTrue(row.getCourseCode().endsWith("-R2"));
        }
    }
    @Test void suppliedWorkbook_shouldParseEveryRowAndMatchIndependentSourceColumns() throws Exception {
        Path path=Path.of("../../资料/信息学院2026-2027-1学期教学任务.xlsx");Assumptions.assumeTrue(Files.isRegularFile(path));
        try(var book=WorkbookFactory.create(path.toFile(),null,true)) {
            var rows=parser.parse(book, false).rows();assertEquals(395,rows.size());int xiasha=0,cangqian=0;
            var fmt=new DataFormatter(Locale.ROOT);
            for(int i=0;i<rows.size();i++) {
                var source=book.getSheetAt(0).getRow(i+1);var actual=rows.get(i);
                assertEquals(fmt.formatCellValue(source.getCell(2)),actual.getCourseName());assertEquals(fmt.formatCellValue(source.getCell(12)),actual.getTeacherName());
                assertEquals(Integer.valueOf(fmt.formatCellValue(source.getCell(7))),actual.getTotalHours());assertEquals(fmt.formatCellValue(source.getCell(5)),actual.getWeeksText());
                assertEquals(fmt.formatCellValue(source.getCell(15)),actual.getSubjectCode());assertEquals(fmt.formatCellValue(source.getCell(17)),actual.getTeachingClass());
                assertEquals(fmt.formatCellValue(source.getCell(19)),String.join(";",actual.getClassGroups()));
                if("下沙".equals(actual.getCampus()))xiasha++;if("仓前".equals(actual.getCampus()))cangqian++;
            }
            assertEquals(71,xiasha);assertEquals(324,cangqian);
        }
    }
    @Test void fieldHelp_shouldListRequiredFieldsBeforeOptionalOnes() {
        var fields=parser.fields();assertEquals(16,fields.size());
        int firstOptional=0;while(firstOptional<fields.size() && fields.get(firstOptional).required())firstOptional++;
        assertEquals(5,firstOptional);
        assertEquals(List.of("课程名称","教学班组成","总学时","课程代码","教学班"),fields.subList(0,5).stream().map(f->f.label()).toList());
        assertEquals(List.of("教师姓名","周次","教学班编号","校区"),fields.subList(5,9).stream().map(f->f.label()).toList());
        assertEquals(List.of("课程理论总学时","课程实验总学时","课程实践总学时","课程实验/实践总学时"),fields.subList(9,13).stream().map(f->f.label()).toList());
        assertEquals("任务总学时", fields.get(13).label());
        assertEquals(List.of("上课时间","学时类型"),fields.subList(14,16).stream().map(f->f.label()).toList());
        assertTrue(fields.subList(firstOptional,fields.size()).stream().noneMatch(f->f.required()));
    }
}
