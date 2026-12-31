package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.icss.backend.modules.agent.task.Operation.*;

class OperationTest {
    @Test void writesRequireAdminAndOnlyRegisteredFields() {
        assertArrayEquals(new String[]{"ADMIN"},OperationController.class.getAnnotation(RequireRole.class).value());
        for(Action action:Action.values()){
            for(String field:List.of("actorId","password","digest","approved","roleCode","url","semesterCode","sql")){
                assertThrows(BusinessException.class,()->new Form(UUID.randomUUID(),"2026-2027-1",action,Map.of(field,"1")).check());
            }
        }
        assertThrows(BusinessException.class,()->new Form(UUID.randomUUID(),"s",Action.USER_ROLE,Map.of("id","1")).check());
        assertThrows(BusinessException.class,()->new Form(UUID.randomUUID(),"s",Action.USER_DELETE,Map.of("id","0")).check());
        assertThrows(BusinessException.class,()->new Form(UUID.randomUUID(),"s",Action.USER_UPDATE,Map.of("enabled","yes")).bool("enabled"));
        assertFalse(new Decision("d","example-secret").toString().contains("example-secret"));
    }

    @Test void importInspectionKeepsSuccessfulRowsAndOriginalImportStillFailsFast() throws Exception {
        try(var book=new XSSFWorkbook()){
            var sheet=book.createSheet();
            int i=0;
            for(var cells:List.of(List.of("课程代码","课程名称","教学班","教学班组成","教师姓名","总学时"),
                    List.of("A","图论","图论1","一班","甲","错误"),List.of("B","代数","代数1","二班","乙","32"))){
                var row=sheet.createRow(i++);
                for(int c=0;c<cells.size();c++)row.createCell(c).setCellValue(cells.get(c));
            }
            var parser=new CourseTaskExcelParser();
            Map<Integer,String> issues=new TreeMap<>();
            var inspected=parser.inspect(book,issues);
            assertEquals(Set.of(2),issues.keySet());
            assertEquals(1,inspected.rows().size());
            assertEquals(3,inspected.rows().get(0).getSourceRow());
            assertThrows(BusinessException.class,()->parser.parse(book));
        }
    }

    @Test void comparisonDoesNotGuessAcrossNamesClassesOrTeachers(){
        var original=new ImportWorkspace.Historical("甲","测试","一班","周一",1,2);
        var changed=new ImportWorkspace.Historical("甲","测试","一班","周一",3,2);
        var other=new ImportWorkspace.Historical("甲","测试","二班","周一",1,2);
        var previous=new ImportWorkspace.History("上学期",List.of(original,other));
        var comparison=ImportWorkspace.compare(previous,List.of(changed,other));
        assertEquals(1,comparison.get("changed"));
        assertEquals(1,comparison.get("same"));
        assertEquals(2,ImportWorkspace.compare(previous,List.of(original,changed)).get("unmatched"));
        var ambiguous=new ImportWorkspace.History("上学期",List.of(original,changed));
        assertEquals(1,ImportWorkspace.compare(ambiguous,List.of(original)).get("unmatched"));
        assertEquals(1,ImportWorkspace.compare(previous,List.of(new ImportWorkspace.Historical("甲","另一个人","一班","周一",1,2))).get("unmatched"));
    }

    @Test void simultaneousGroupsRequireSeparateQueries() {
        var plan=new TaskPlanner.Plan(Set.of(),TaskPlanner.Group.TEACHER,"","","",false);
        var failure=assertThrows(BusinessException.class,()->plan.validate("待排和已排分别按教师统计"));
        assertTrue(failure.getMessage().contains("两次查询"));
    }
}
