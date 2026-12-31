package com.icss.backend.modules.schedule;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.util.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TheoryLabBindingSupportTest {
    static Course course(long id, String teachingClass, int units) {
        Course c = new Course(); c.setId(id); c.setSemesterId(1L); c.setIsActive(1);
        c.setSubjectCode("GIS01"); c.setTeachingClass(teachingClass); c.setCourseName("地理信息系统");
        c.setTeacherName("教师甲"); c.setClassGroup("甲班;乙班"); c.setWeeksText("1-16");
        c.setDefaultLessonCount(units); c.setTotalHours(units * 16); return c;
    }
    static PlacementDTO placement(long id, String day, int start, int span) {
        PlacementDTO p = new PlacementDTO(); p.setCourseId(id); p.setClassName("甲班");
        p.setDay(day); p.setStartUnit(start); p.setSpan(span); return p;
    }
    @Test void parserPreservesActualTeachingClassEvenWhenTeachingClassIdHasNoSuffix() throws Exception {
        try (var workbook = new XSSFWorkbook()) {
            var sheet = workbook.createSheet(); com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for (int i = 1; i <= 2; i++) {
                var row = sheet.createRow(i); row.createCell(4).setCellValue("教师甲");
                row.createCell(7).setCellValue("GIS01"); row.createCell(8).setCellValue("地理信息系统");
                row.createCell(9).setCellValue(i == 1 ? "2026-01" : "2026-01A");
                row.createCell(10).setCellValue("甲班;乙班"); row.createCell(12).setCellValue(i == 1 ? 32 : 16);
                row.createCell(15).setCellValue("unrelated-id-" + i); row.createCell(16).setCellValue("1-16");
            }
            var rows = new CourseTaskExcelParser().parse(workbook);
            assertEquals("2026-01", rows.get(0).getTeachingClass()); assertEquals("2026-01A", rows.get(1).getTeachingClass());
            assertEquals("GIS01", rows.get(1).getSubjectCode()); assertEquals(2, rows.get(0).getLessonCount());
            assertEquals(1, rows.get(1).getLessonCount());
        }
    }
    @Test void suffixIsOnlyTakenFromTeachingClassAndOnlyAtTheEnd() {
        Course c = course(1,"A班",2); c.setCourseCode("somethingA-R2"); assertFalse(TheoryLabBindingSupport.isExperimental(c));
        c.setTeachingClass("班AA"); assertTrue(TheoryLabBindingSupport.isExperimental(c));
        c.setTeachingClass(null); assertFalse(TheoryLabBindingSupport.isExperimental(c));
    }
    @Test void thresholdsAndUnpairedCourses() {
        for (int theory = 1; theory <= 6; theory++) for (int lab = 1; lab <= 6; lab++) {
            var pair = TheoryLabBindingSupport.pairs(List.of(course(1,"班",theory),course(2,"班A",lab))).get(0);
            assertTrue(pair.bound());
            var rules = ScheduleRules.defaults();
            assertEquals(theory + lab <= 4, pair.bound(rules));
            pair.theory().setTheoryLabBound(false); assertFalse(pair.bound()); assertFalse(pair.bound(rules));
            pair.theory().setTheoryLabBound(true); assertTrue(pair.bound());
        }
        assertTrue(TheoryLabBindingSupport.pairs(List.of(course(1,"班A",1))).isEmpty());
    }
    @Test void sourceTimedAndPublicCoursesAreNeverBindingCandidatesAtAnyDuration() {
        for (int[] counts : List.of(new int[]{1,1}, new int[]{2,1}, new int[]{2,2})) {
            for (boolean timedTheory : List.of(false,true)) {
                Course theory=course(1,"班",counts[0]), lab=course(2,"班A",counts[1]);
                (timedTheory ? theory : lab).setTaskTimeText("星期一第1-1节{1-16周}");
                assertTrue(TheoryLabBindingSupport.pairs(List.of(theory,lab)).isEmpty());
                theory.setTaskTimeText(null); lab.setTaskTimeText(null);
                lab.setPublicImportId(9L);
                assertTrue(TheoryLabBindingSupport.pairs(List.of(theory,lab)).isEmpty());
            }
        }
    }
    @Test void differentIdentityFieldsNeverBindAndClassOrderDoesNotMatter() {
        for (int variant = 0; variant < 7; variant++) {
            Course left=course(1,"班",2), right=course(2,"班A",1);
            switch(variant) {
                case 0 -> right.setSubjectCode("OTHER"); case 1 -> right.setCourseName("其他课");
                case 2 -> right.setTeacherName("其他教师"); case 3 -> right.setClassGroup("其他班");
                case 4 -> right.setWeeksText("2-16"); case 5 -> right.setSemesterId(2L); case 6 -> right.setLocation("其他教室");
            }
            assertTrue(TheoryLabBindingSupport.pairs(List.of(left,right)).isEmpty(),"variant="+variant);
        }
        Course right=course(2,"班A",1); right.setClassGroup("乙班;甲班;甲班");
        assertEquals(1,TheoryLabBindingSupport.pairs(List.of(course(1,"班",2),right)).size());
    }
    @Test void ambiguousIdentityIsRejectedAndMissingOldMetadataIsNotGuessed() {
        assertThrows(BusinessException.class,()->TheoryLabBindingSupport.pairs(List.of(course(1,"班",2),course(2,"班A",1),course(3,"班A",1))));
        Course old=course(1,null,2); old.setCourseCode("班-R2");
        assertTrue(TheoryLabBindingSupport.pairs(List.of(old,course(2,"班A",1))).isEmpty());
    }
    @Test void exhaustiveStartsRequireContiguousTheoryFirstInsideOneConfiguredPart() {
        for (var counts : List.of(new ScheduleRules.PeriodCounts(4,4,4),new ScheduleRules.PeriodCounts(5,4,3),
                new ScheduleRules.PeriodCounts(1,2,6),new ScheduleRules.PeriodCounts(6,6,6))) {
            for (boolean cross : List.of(false,true)) for (int theory=1;theory<=4;theory++) for(int lab=1;lab<=4;lab++) {
                Course t=course(1,"班",theory), l=course(2,"班A",lab); t.setTheoryLabBound(true);
                var rules=new ScheduleRules(counts,true,cross,1L);
                for(int start=1;start<=rules.totalPeriods();start++) {
                    var placements=List.of(placement(1,"周一",start,theory),placement(2,"周一",start+theory,lab));
                    boolean expected=start+theory+lab-1<=rules.totalPeriods()
                            && rules.partOf(start)==rules.partOf(start+theory+lab-1);
                    if(expected || !TheoryLabBindingSupport.pairs(List.of(t,l)).get(0).bindable(rules)) assertDoesNotThrow(()->TheoryLabBindingSupport.validatePlacements(placements,List.of(t,l),rules));
                    else assertThrows(BusinessException.class,()->TheoryLabBindingSupport.validatePlacements(placements,List.of(t,l),rules));
                }
            }
        }
    }
    @Test void partialReverseGapWrongDayAndForgedDurationAreRejectedEvenWithOverlapAndCrossEnabled() {
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),true,true,1L);
        var map=Map.of(1L,course(1,"班",2),2L,course(2,"班A",1));
        for(var invalid: List.of(List.of(placement(1,"周一",1,2)),
                List.of(placement(1,"周一",2,2),placement(2,"周一",1,1)),
                List.of(placement(1,"周一",1,2),placement(2,"周一",4,1)),
                List.of(placement(1,"周一",1,2),placement(2,"周二",3,1)),
                List.of(placement(1,"周一",1,1),placement(2,"周一",2,1)))) {
            assertThrows(BusinessException.class,()->TheoryLabBindingSupport.validatePlacements(invalid,map.values(),rules));
        }
        assertTrue(ManualScheduleValidator.validate(List.of(),map,1L,rules).isEmpty());
    }
    @Test void overThreeRemainsIndependentUntilSelected() {
        Course t=course(1,"班",2),l=course(2,"班A",2);
        var placements=List.of(placement(1,"周一",1,2),placement(2,"周二",1,2));
        assertDoesNotThrow(()->ManualScheduleValidator.validate(placements,Map.of(1L,t,2L,l),1L,ScheduleRules.defaults()));
        t.setTheoryLabBound(true);
        assertDoesNotThrow(()->ManualScheduleValidator.validate(placements,Map.of(1L,t,2L,l),1L,ScheduleRules.defaults()));
        assertThrows(BusinessException.class,()->TheoryLabBindingSupport.validatePlacements(placements,List.of(t,l),ScheduleRules.defaults()));
    }
    @Test void manualSaveAllowsSeparatedDaysGapsReverseOrderAndPartsButRequiresCompleteOriginalDurations() {
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),false,false,1L);
        var map=Map.of(1L,course(1,"班",2),2L,course(2,"班A",1));
        for(var placements:List.of(
                List.of(placement(1,"周一",1,2),placement(2,"周二",5,1)),
                List.of(placement(1,"周一",1,2),placement(2,"周一",4,1)),
                List.of(placement(1,"周一",3,2),placement(2,"周一",1,1)),
                List.of(placement(1,"周一",3,2),placement(2,"周一",5,1)))) {
            assertEquals(4,ManualScheduleValidator.validate(placements,map,1L,rules).size());
        }
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(placement(1,"周一",1,2)),map,1L,rules));
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(placement(1,"周一",1,1),placement(2,"周二",1,1)),map,1L,rules));
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(placement(1,"周一",1,2),placement(2,"周一",2,1)),map,1L,rules));
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(placement(1,"周一",4,2),placement(2,"周二",1,1)),map,1L,rules));
    }
}
