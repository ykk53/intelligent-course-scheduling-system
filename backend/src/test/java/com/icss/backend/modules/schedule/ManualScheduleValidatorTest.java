package com.icss.backend.modules.schedule;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManualScheduleValidatorTest {
    @Test void validate_teacherConflict_shouldIdentifyTeacherCoursesAndOverlappingPeriods() {
        Course first = course(1), second = course(2);
        first.setCourseName("课程甲"); second.setCourseName("课程乙"); second.setTeacherName(first.getTeacherName());
        PlacementDTO left = placement(1,1,2,null), right = placement(2,2,1,null);
        BusinessException error = assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(
                List.of(left,right),Map.of(1L,first,2L,second),1L,
                new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),true,false,0L)));
        assertTrue(error.getMessage().contains("教师1"));
        assertTrue(error.getMessage().contains("周一第2–2节"));
        assertTrue(error.getMessage().contains("课程甲（测试班）与课程乙（测试班）"));
    }
    @Test void validate_partialSharedCourse_shouldCompleteAllClasses() {
        Course course = course(1); course.setClassGroup("测试班;合班");
        var result = ManualScheduleValidator.validate(List.of(placement(1, 1, 2, "旧地点")), Map.of(1L, course),
                1L, ScheduleRules.defaults());
        assertEquals(2, result.size());
        assertEquals("合班", result.get(1).getClassName());
        assertEquals(1, result.get(1).getStartUnit());
        assertNull(result.get(1).getRoomName());
    }
    @Test void validate_completedClassHasConflict_shouldRejectWholeGroup() {
        Course first = course(1); first.setClassGroup("测试班;合班");
        Course second = course(2); second.setClassGroup("合班");
        PlacementDTO occupied = placement(2, 1, 2, null); occupied.setClassName("合班");
        assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(
                List.of(placement(1, 1, 2, null), occupied), Map.of(1L, first, 2L, second), 1L, ScheduleRules.defaults()));
    }
    @Test void validate_sharedCourseDifferentTimes_shouldRejectEvenWhenNoOverlap() {
        Course course = course(1); course.setClassGroup("测试班;合班");
        PlacementDTO other = placement(1, 3, 2, null); other.setClassName("合班");
        assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(
                List.of(placement(1, 1, 2, null), other), Map.of(1L, course), 1L, ScheduleRules.defaults()));
    }
    @Test void validate_overlapEnabled_differentTeachersAndRooms_shouldPass() {
        assertDoesNotThrow(() -> validate(true, placement(1, 1, 2, "A"), placement(2, 1, 2, "B")));
    }
    @Test void validate_overlapDisabled_shouldRejectSameClass() {
        assertThrows(BusinessException.class, () -> validate(false, placement(1, 1, 2, "A"), placement(2, 1, 2, "B")));
    }
    @Test void validate_overlapEnabled_sameLegacyRoom_shouldPass() {
        assertDoesNotThrow(() -> validate(true, placement(1, 1, 2, "A"), placement(2, 1, 2, "A")));
    }
    @Test void validate_crossPeriodDisabled_shouldReject() {
        assertThrows(BusinessException.class, () -> validate(true, placement(1, 4, 2, "A")));
    }
    @Test void validate_legacyLocationWithoutRoomResource_shouldPass() {
        assertDoesNotThrow(() -> validate(true, placement(1, 1, 2, "UNKNOWN")));
    }
    @Test void validate_foreignSemester_shouldReject() {
        Course course = course(1); course.setSemesterId(2L);
        assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(List.of(placement(1, 1, 2, "A")),
                Map.of(1L, course), 1L, ScheduleRules.defaults()));
    }
    @Test void validate_overlapEnabled_sameTeacher_shouldReject() {
        Course first = course(1), second = course(2); second.setTeacherName(first.getTeacherName());
        assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(List.of(placement(1, 1, 2, "A"), placement(2, 1, 2, "B")),
                Map.of(1L, first, 2L, second), 1L, new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4), true, false, 0L)));
    }
    @Test void validate_noRoom_shouldPass() {
        assertDoesNotThrow(() -> validate(false, placement(1, 1, 2, null)));
    }
    @Test void validate_legacyLocationTooLong_shouldStillRejectBeforeDatabaseWrite() {
        assertThrows(BusinessException.class, () -> validate(true, placement(1, 1, 2, "A".repeat(101))));
    }
    @Test void validate_sharedCourseWithDifferentLegacyLocations_shouldRemainOneLesson() {
        Course course = course(1); course.setClassGroup("测试班;合班");
        PlacementDTO left = placement(1, 1, 2, "A"), right = placement(1, 1, 2, "B");
        right.setClassName("合班");
        assertDoesNotThrow(() -> ManualScheduleValidator.validate(List.of(left, right), Map.of(1L, course),
                1L, ScheduleRules.defaults()));
    }
    private void validate(boolean overlap, PlacementDTO... placements) {
        ManualScheduleValidator.validate(List.of(placements), Map.of(1L, course(1), 2L, course(2)), 1L,
                new ScheduleRules(new ScheduleRules.PeriodCounts(4, 4, 4), overlap, false, 0L));
    }
    private Course course(long id) {
        Course course = new Course(); course.setId(id); course.setSemesterId(1L); course.setIsActive(1);
        course.setClassGroup("测试班"); course.setTeacherName("教师" + id); return course;
    }
    private PlacementDTO placement(long id, int start, int span, String room) {
        PlacementDTO placement = new PlacementDTO(); placement.setCourseId(id); placement.setClassName("测试班");
        placement.setDay("周一"); placement.setStartUnit(start); placement.setSpan(span); placement.setRoomName(room); return placement;
    }
}
