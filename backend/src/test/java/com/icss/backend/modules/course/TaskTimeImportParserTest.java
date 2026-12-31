package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import com.icss.backend.modules.course.util.TaskTimeSupport;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskTimeImportParserTest {
    CourseTaskExcelParser.ParseResult parse(String time, String type, boolean modern) throws Exception {
        try(var book=new XSSFWorkbook()) {
            var sheet=book.createSheet();
            var headers=List.of(modern?"课程":"课程名称",modern?"班级组成":"教学班组成","任务总学时","课程代码","教学班","教师姓名","周次","上课时间","学时类型");
            var values=List.of("程序设计","甲班;乙班","64","P1","P1","教师甲","1-16周",time,type);
            var h=sheet.createRow(0);var r=sheet.createRow(1);
            for(int i=0;i<headers.size();i++) {h.createCell(i).setCellValue(headers.get(i));r.createCell(i).setCellValue(values.get(i));}
            return new CourseTaskExcelParser().parse(book,true);
        }
    }
    @Test void timeOverridesConvertedHoursAndExplicitTypeOverridesLegacySuffix() throws Exception {
        var row=parse("星期二第3-3节{1-16周}","实验",true).rows().get(0);
        assertEquals(1,row.getLessonCount());assertEquals("实验",row.getTaskHourType());
        assertEquals("1-16周",row.getWeeksText());assertEquals(List.of("甲班","乙班"),row.getClassGroups());
    }
    @Test void blankTimeLeavesOrdinaryTaskConversionAndOldHeadersCompatible() throws Exception {
        var row=parse("","",false).rows().get(0);
        assertEquals(4,row.getLessonCount());assertEquals("",row.getTaskTimeText());assertNull(row.getTaskHourType());
    }
    @Test void multipleIndependentArrangementsKeepAllPeriodsAndWeeks() throws Exception {
        var rows=parse("星期二第1-3,6-7节{11-12周};星期二第1-3,6-8节{13周}","实践",true).rows();
        assertEquals(3,rows.size());
        assertEquals(Set.of("星期二第1-3节{11-13周}","星期二第6-7节{11-12周}","星期二第6-8节{13周}"),
            rows.stream().map(CourseTaskExcelParser.ParsedCourseTaskRow::getTaskTimeText).collect(java.util.stream.Collectors.toSet()));
        assertEquals(Set.of(2,3),rows.stream().map(CourseTaskExcelParser.ParsedCourseTaskRow::getLessonCount).collect(java.util.stream.Collectors.toSet()));
    }
    @Test void samePositionRepeatedWeeksAreMergedAndDifferentPositionsRemainIndependent() throws Exception {
        var result=parse("星期一第1-2节{1-8周};星期一第1-2节{9-16周};星期三第3-4节{1-16周}","理论",true);
        assertEquals(1,result.totalRows());assertEquals(2,result.rows().size());
        assertTrue(result.rows().stream().allMatch(r -> r.getWeeksText().equals("1-16周")));
    }
    @Test void malformedNonemptyTimeNeverFallsBackToHours() {
        for(String time:List.of("周一1-2","星期一第2-1节{1-16周}","星期一第1-2节{0-16周}",
            "星期一第1-2节{1-16周};","星期六第1-2节{1-16周}","星期一第1-2节{1-99999周}"))
            assertThrows(BusinessException.class,()->parse(time,"理论",true),time);
    }
    @Test void oddEvenWeeksAndFullWidthPunctuationAreSupported() {
        var times=TaskTimeSupport.occurrences("星期一第１－２节｛１－８周（单）｝；星期三第３节{2-8周(双)}");
        assertEquals(List.of(1,3,5,7),times.get(0).weeks());assertEquals(List.of(2,4,6,8),times.get(1).weeks());
    }
    @Test void explicitUnknownHourTypeIsRejected() {assertThrows(BusinessException.class,()->parse("","未知",true));}
}
