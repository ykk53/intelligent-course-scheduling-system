package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.*;
import static com.icss.backend.modules.agent.task.TaskContracts.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskControlTest {
    @Test void staleRunsAndRevisionsCannotReuseConfirmation() {
        var t=new Task();t.runId=UUID.randomUUID();t.previewId=UUID.randomUUID();
        var c=new Command(UUID.randomUUID(),1,t.runId,null,null,null,null,t.previewId,"hash",null,null,null,null,null);
        t.check(c);
        t.revision++;
        assertThrows(BusinessException.class,()->t.check(c));
        t.revision--;t.revoke();
        assertThrows(BusinessException.class,()->t.check(c));assertNull(t.previewId);
    }
    @Test void nextTermCannotSilentlyUseSelectedSemester() {
        var term=new Semester();term.setStartDate(LocalDate.of(2026,9,1));
        var now=LocalDate.of(2026,12,20);
        assertThrows(BusinessException.class,()->TaskPlanner.checkSemester("帮我排下学期的课",term,now));
        term.setStartDate(LocalDate.of(2027,2,1));
        TaskPlanner.checkSemester("帮我排下学期的课",term,now);
        assertEquals("周四下午禁排",TaskPlanner.requirements("帮我完成下学期排课，周四下午禁排"));
    }
    @Test void verifiedReadPlanNeverInventsScope() {
        var plan=new TaskPlanner.Plan(Set.of(),TaskPlanner.Group.CLASS,"张甲","","",true);
        assertThrows(BusinessException.class,()->plan.validate("找出所有课程"));
        plan.validate("查张甲的课");
    }
    @Test void checkpointsRetainOldBranches() {
        var t=new Task();t.goal="第一版";t.checkpoint(true);t.revision++;t.goal="第二版";t.checkpoint(false);
        assertEquals("第一版",t.checkpoints.get(0).goal());
        assertTrue(t.checkpoints.get(0).candidate());assertEquals(2,t.checkpoints.size());
    }
}
