package com.icss.backend.modules.agent.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ImportRecoveryTest {
    private final ObjectMapper json=new ObjectMapper();

    @Test void disabledWorkspaceLeavesUninstalledOperationTablesAlone(){
        var db=mock(JdbcTemplate.class);
        var props=mock(AgentProperties.class);
        when(props.isEnabled()).thenReturn(true);
        var worker=new ImportTrials(db,mock(TaskTrials.class),mock(TaskRepository.class),
                mock(RequirementContextService.class),json,mock(PlatformTransactionManager.class),props,true,false);
        worker.afterSingletonsInstantiated();
        worker.close();
        verifyNoInteractions(db);
    }

    @Test void importChangesReportCountsAndNamesOnly(){
        Map<String,Object> impact=new LinkedHashMap<>();
        for(String name:List.of("replaceCourses","preservePublic","savedPositions","lessons","exports","plans","drafts"))
            impact.put(name,0);
        var old=json.valueToTree(impact);
        impact.put("replaceCourses",5);
        impact.put("lessons",2);
        var changes=OperationService.compare(Map.of("教师登记","old","学期设置","stable"),
                Map.of("教师登记","new","学期设置","stable"),old,impact);
        assertTrue(changes.stale());
        assertEquals(List.of("教师登记"),changes.changes());
        assertEquals(List.of(new Operation.CountChange("replaceCourses",0,5),
                new Operation.CountChange("lessons",0,2)),changes.counts());
    }

    @Test void unclassifiedChangesStillBlockOldPayloads(){
        var impact=Map.<String,Object>of("replaceCourses",4,"preservePublic",0,"savedPositions",0,
                "lessons",0,"exports",0,"plans",0,"drafts",0);
        var changes=OperationService.compare(null,Map.of(),json.valueToTree(impact),impact);
        assertTrue(changes.stale());
        assertFalse(changes.changes().isEmpty());
        assertTrue(changes.counts().isEmpty());
    }
}
