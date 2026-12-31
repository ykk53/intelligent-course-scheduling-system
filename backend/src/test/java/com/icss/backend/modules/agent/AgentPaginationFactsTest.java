package com.icss.backend.modules.agent;

import com.icss.backend.modules.agent.service.AgentReplyFacts;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentPaginationFactsTest {
    final AgentRuntimeV3Test f = new AgentRuntimeV3Test();
    @BeforeEach void setup() { f.setup(); }
    @AfterEach void clear() { f.clear(); }

    @Test void aPageOfRowsStillPublishesCompleteDailyStatistics() {
        var saved = new ScheduleResultVO();
        saved.setRules(ScheduleRules.defaults());
        List<PlacementDTO> rows = new ArrayList<>();
        for (int i = 0; i < 26; i++) {
            var row = f.row(i + 1, i / 5 + 1);
            row.setDay(List.of("周一", "周二", "周三", "周四", "周五").get(i % 5));
            rows.add(row);
        }
        saved.setPlacements(rows);
        when(f.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var context = f.open("complete-statistics-paged-rows");
        var nativeResult = f.tools.execute(context, "read_timetable", f.args("class_name", "地信221"));
        var value = f.mapper.valueToTree(AgentReplyFacts.publish(context, "read_timetable", nativeResult, f.mapper));
        assertTrue(value.path("truncated").asBoolean());
        assertEquals(12, value.path("facts").path("placements").size());
        assertTrue(value.path("facts").path("read_coverage").path("statistics_complete").asBoolean());
        var clauses = value.path("facts").path("reply_facts");
        var loads = new ArrayList<String>();
        clauses.forEach(clause -> { if (clause.path("kind").asText().equals("daily_load")) loads.add(clause.path("text").asText()); });
        assertTrue(loads.stream().anyMatch(text -> text.contains("周一") && text.contains("合计6课时")));
        assertTrue(loads.stream().anyMatch(text -> text.contains("周五") && text.contains("合计5课时")));
        assertTrue(clauses.toString().contains("共26个班级课块，合计26课时"));
    }
}
