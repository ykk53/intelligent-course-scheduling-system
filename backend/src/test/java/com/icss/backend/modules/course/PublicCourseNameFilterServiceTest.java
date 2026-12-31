package com.icss.backend.modules.course;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.*;
import com.icss.backend.modules.course.repository.*;
import com.icss.backend.modules.course.service.*;
import com.icss.backend.modules.course.util.PublicCourseExcelParser;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PublicCourseNameFilterServiceTest {
    final SemesterRepository semesters=mock(SemesterRepository.class);
    final CourseRepository courses=mock(CourseRepository.class);
    final PublicCourseImportRepository imports=mock(PublicCourseImportRepository.class);
    final ManualScheduleEntryRepository entries=mock(ManualScheduleEntryRepository.class);
    final ScheduleJobRepository jobs=mock(ScheduleJobRepository.class);
    final ScheduleRuleService rules=mock(ScheduleRuleService.class);
    final TeachingTaskRegistrationService registration=mock(TeachingTaskRegistrationService.class);
    final CourseDeletionService deletion=mock(CourseDeletionService.class);
    final EntityManager em=mock(EntityManager.class);
    final Semester semester=new Semester();
    final List<Course> catalog=new ArrayList<>();
    final List<ManualScheduleEntry> saved=new ArrayList<>();
    final AtomicReference<PublicCourseImport> batch=new AtomicReference<>();
    final PublicCourseImportService service=new PublicCourseImportService(semesters,courses,imports,new PublicCourseExcelParser(),
            entries,jobs,rules,registration,deletion,em,new ObjectMapper());

    @BeforeEach void setup() {
        semester.setId(1L);semester.setCode("2036-2037-1");semester.setNeedsSchedule(1);
        when(semesters.findByCodeForUpdate(semester.getCode())).thenReturn(Optional.of(semester));
        when(semesters.findByCode(semester.getCode())).thenReturn(Optional.of(semester));
        when(semesters.findById(1L)).thenReturn(Optional.of(semester));
        when(courses.findBySemesterIdAndIsActive(1L,1)).thenAnswer(i->new ArrayList<>(catalog));
        when(courses.save(any(Course.class))).thenAnswer(i->{Course c=i.getArgument(0);c.setId(100L+catalog.size());catalog.add(c);return c;});
        when(imports.findBySemesterId(1L)).thenAnswer(i->Optional.ofNullable(batch.get()));
        when(imports.saveAndFlush(any())).thenAnswer(i->{PublicCourseImport b=i.getArgument(0);ReflectionTestUtils.setField(b,"id",20L);batch.set(b);return b;});
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenAnswer(i->new ArrayList<>(saved));
        when(entries.save(any())).thenAnswer(i->{ManualScheduleEntry p=i.getArgument(0);saved.add(p);return p;});
        when(rules.getSavedRules(semester)).thenReturn(ScheduleRules.legacy());when(rules.serialize(any())).thenReturn("{}");
        Query query=mock(Query.class);when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyInt(),any())).thenReturn(query);
        catalog.add(task("数字逻辑","1-TASK"));
    }
    Course task(String name,String code) {
        Course c=new Course();c.setId((long)catalog.size()+1);c.setSemesterId(1L);c.setIsActive(1);c.setCourseCode(code);
        c.setCourseName(name);c.setClassGroup("任务班");c.setTeacherName("任务教师");c.setDefaultLessonCount(1);
        c.setTotalHours(16);c.setWeeksText("1-16周");c.setTheoryLabBound(false);return c;
    }
    MockMultipartFile file(String... lines) throws Exception {
        try(var b=new XSSFWorkbook();var out=new ByteArrayOutputStream()) {
            var s=b.createSheet("混合课表");var h=s.createRow(0);h.createCell(1).setCellValue("节次");h.createCell(2).setCellValue("公共班课表");
            var r=s.createRow(1);r.createCell(0).setCellValue("星期二");r.createCell(1).setCellValue("2-2");r.createCell(2).setCellValue(String.join("\n",lines));
            b.write(out);return new MockMultipartFile("file","mixed.xlsx","application/octet-stream",out.toByteArray());
        }
    }
    String publicLine() {return "公共英语★ 地点:线上 周数:1-16周(2-2节) 教师:公共教师";}
    ManualScheduleEntry placement(Course c) {
        var p=new ManualScheduleEntry();p.setSemesterId(1L);p.setCourseId(c.getId());p.setClassName(c.getClassGroup());
        p.setDay("周二");p.setStartUnit(2);p.setSpanUnits(1);p.setSortOrder(0);return p;
    }
    @Test void pendingImportedTaskNamesFilterOtherTeachersAndClassesWithoutRequiringSavedPositions() throws Exception {
        var status=service.importFile(file("数字逻辑○ 地点:未知 周数:无效",publicLine()),semester.getCode());
        assertEquals(1,status.courseCount());assertEquals(1,status.filteredEntries().size());
        assertEquals("数字逻辑",status.filteredEntries().get(0).courseName());assertEquals(2,catalog.size());
        assertEquals(1,saved.size());assertNull(service.status(semester.getCode()).filteredEntries());
    }
    @Test void nonemptyScheduleKeepsMovedTaskPositionsAndLockState() throws Exception {
        var task=catalog.get(0);task.setTaskTimeText("星期一第1-1节{1-16周}");task.setImportPositionLocked(false);
        var p=placement(task);p.setDay("周三");saved.add(p);
        service.importFile(file(publicLine()),semester.getCode());
        assertEquals(2,saved.size());assertSame(p,saved.get(0));assertEquals("周三",p.getDay());assertFalse(task.isImportPositionLocked());
        verify(registration).synchronize(semester);
    }
    @Test void mergingValidatesTeacherConflictsAgainstExistingOrdinaryCourses() throws Exception {
        catalog.get(0).setTeacherName("公共教师");saved.add(placement(catalog.get(0)));
        var error=assertThrows(BusinessException.class,()->service.importFile(file(publicLine()),semester.getCode()));
        assertTrue(error.getMessage().contains("教师"));verifyNoInteractions(registration);
    }
    @Test void mergingRejectsOrdinaryClassOverlapWithPublicOccupancy() throws Exception {
        catalog.get(0).setClassGroup("公共班");saved.add(placement(catalog.get(0)));
        var error=assertThrows(BusinessException.class,()->service.importFile(file(publicLine()),semester.getCode()));
        assertTrue(error.getMessage().contains("班级时间冲突"));
    }
    @Test void manuallyAddedCoursesAloneDoNotSatisfyTaskImportPrerequisite() throws Exception {
        catalog.get(0).setCourseCode("MANUAL-test");
        var error=assertThrows(BusinessException.class,()->service.importFile(file(publicLine()),semester.getCode()));
        assertTrue(error.getMessage().contains("请先导入"));assertNull(batch.get());verify(courses,never()).save(any());
    }
    @Test void longImportedCodesAndExcludedTasksStillProvideNames() throws Exception {
        catalog.get(0).setCourseCode("IMPORT-long-code");catalog.get(0).setScheduleExcluded(true);
        var status=service.importFile(file("数字逻辑",publicLine()),semester.getCode());assertEquals(1,status.filteredEntries().size());
    }
    @Test void allFilteredInputAndMalformedPublicInputNeverCreateBatchOrCourses() throws Exception {
        for(var file:List.of(file("数字逻辑"),file("数字逻辑","未登记课程"))) {
            assertThrows(BusinessException.class,()->service.importFile(file,semester.getCode()));
            assertNull(batch.get());verify(courses,never()).save(any());verify(imports,never()).saveAndFlush(any());
        }
    }
    @Test void existingBatchAndRunningSolveAndHistoricalSemesterRemainProtected() throws Exception {
        batch.set(new PublicCourseImport());assertThrows(BusinessException.class,()->service.importFile(file(publicLine()),semester.getCode()));
        batch.set(null);when(jobs.existsBySemesterIdAndStatusIn(eq(1L),anyList())).thenReturn(true);
        assertThrows(BusinessException.class,()->service.importFile(file(publicLine()),semester.getCode()));
        when(jobs.existsBySemesterIdAndStatusIn(eq(1L),anyList())).thenReturn(false);semester.setNeedsSchedule(0);
        assertThrows(BusinessException.class,()->service.importFile(file(publicLine()),semester.getCode()));verify(courses,never()).save(any());
    }
}
