package com.icss.backend.modules.schedule;

import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.common.exception.BusinessException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WeeklyScheduleScopeTest {
    @Test void concentratedPractice_shouldBeExcludedRegardlessOfTeacherOrClass() {
        for (String name : List.of("专业实习", "专业见习", "专业实训与技能达标1", "专业实训与技能达标2",
                "专业实训与技能达标3", "毕业论文（设计）", " 毕业论文 ( 设计 ) ", "毕业论文", "毕业设计")) {
            assertFalse(WeeklyScheduleScope.includes(course(name)), name);
        }
    }
    @Test void ordinaryWeeklyCourses_shouldNotBeExcludedByBroadKeywordOrGroupTeacher() {
        for (String name : List.of("GIS应用技能大赛实训", "GIS开发大赛实训", "数字测图技能实训", "遥感与GIS应用综合实习", "高等数学",
                "教育见习指导", "教育见习理论", "教育实习")) {
            Course course = course(name); course.setTeacherName("测甲丙（信）");
            assertTrue(WeeklyScheduleScope.includes(course), name);
        }
    }
    @Test void educationObservation_shouldParticipateUntilManuallyExcluded() {
        for (String name : List.of("教育见习", " 教育 见习 ", "\u3000教育见习\u3000")) {
            Course course = course(name);
            course.setTeacherName("测甲丙（信）");
            course.setDefaultLessonCount(2);
            assertFalse(WeeklyScheduleScope.automaticallyExcluded(course), name);
            assertTrue(WeeklyScheduleScope.includes(course), name);
            course.setScheduleExcluded(true);
            assertFalse(WeeklyScheduleScope.includes(course), name);
            assertFalse(WeeklyScheduleScope.automaticallyExcluded(course), name);
            assertEquals(name, course.getCourseName());
            assertEquals(1, course.getIsActive());
        }
    }
    @Test void manualSave_shouldAllowEducationObservationUnlessManuallyExcluded() {
        PlacementDTO entry = new PlacementDTO(); entry.setCourseId(1L); entry.setClassName("A");
        entry.setDay("周一"); entry.setStartUnit(1); entry.setSpan(2);
        Course education = course("教育见习");
        assertEquals(1, ManualScheduleValidator.validate(List.of(entry), Map.of(1L, education), 1L, ScheduleRules.defaults()).size());
        education.setScheduleExcluded(true);
        BusinessException error = assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(
                List.of(entry), Map.of(1L, education), 1L, ScheduleRules.defaults()));
        assertTrue(error.getMessage().contains("教育见习"));
        assertTrue(error.getMessage().contains("不进入每周课表"));
    }
    @Test void manualSave_shouldRejectExcludedCourseWithActionableReason() {
        PlacementDTO entry = new PlacementDTO(); entry.setCourseId(1L); entry.setClassName("A");
        entry.setDay("周一"); entry.setStartUnit(1); entry.setSpan(2);
        BusinessException error = assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(
                List.of(entry), Map.of(1L, course("毕业论文（设计）")), 1L, ScheduleRules.defaults()));
        assertTrue(error.getMessage().contains("不进入每周课表"));
    }
    private Course course(String name) {
        Course course = new Course(); course.setId(1L); course.setSemesterId(1L); course.setIsActive(1);
        course.setCourseName(name); course.setClassGroup("A"); return course;
    }
}
