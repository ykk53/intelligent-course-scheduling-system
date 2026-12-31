package com.icss.backend.modules.schedule.requirements;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** The Python parser rejects unknown timeRules fields; execution settings must not cross that boundary. */
class ParseContextSerializationTest {
    @Test void parserContextSerializesOnlyFieldsTheParserAccepts() throws Exception {
        var rules = new ScheduleRules(new ScheduleRules.PeriodCounts(5, 4, 3), true, false, 37L, 7);
        var context = new RequirementContracts.ParseContext("避开周五下午", List.of("避开周五下午"), List.of(), rules);
        var json = new ObjectMapper().writeValueAsString(context);
        assertTrue(json.contains("\"periodCounts\""));
        assertTrue(json.contains("\"version\":37"));
        assertFalse(json.contains("solveTimeLimitMinutes"));
    }
}
