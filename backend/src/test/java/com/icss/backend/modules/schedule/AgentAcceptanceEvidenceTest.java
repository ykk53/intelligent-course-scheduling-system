package com.icss.backend.modules.schedule;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AgentAcceptanceEvidenceTest {
    JsonNode json(String value)throws Exception{return AgentAcceptanceEvidence.MAPPER.readTree(value);}
    @Test void sourceSlotAndDayCannotBeStitchedFromDifferentScopes()throws Exception {
        var expected=json("{\"semester_code\":\"2038-2039-1\",\"source\":\"draft\",\"draft_slot\":2,\"day\":5}");
        assertFalse(AgentAcceptanceEvidence.scopeMatches(json("{\"semester_code\":\"2038-2039-1\",\"source\":\"draft\",\"draft_slot\":1,\"day\":5}"),expected));
        assertFalse(AgentAcceptanceEvidence.scopeMatches(json("{\"semester_code\":\"2038-2039-1\",\"source\":\"draft\",\"draft_slot\":2,\"day\":2}"),expected));
        assertTrue(AgentAcceptanceEvidence.scopeMatches(json("{\"semester_code\":\"2038-2039-1\",\"source\":\"draft\",\"draft_slot\":2,\"day\":5}"),expected));
    }
    @Test void missingNullAndStringDayNeverMeanFullWeek()throws Exception {
        var expected=json("{\"semester_code\":\"2038-2039-1\",\"source\":\"saved\",\"day\":5}");
        for(String suffix:new String[]{"",",\"day\":null",",\"day\":\"0\"",",\"day\":8"})
            assertFalse(AgentAcceptanceEvidence.scopeMatches(json("{\"semester_code\":\"2038-2039-1\",\"source\":\"saved\""+suffix+"}"),expected));
        assertTrue(AgentAcceptanceEvidence.scopeMatches(json("{\"semester_code\":\"2038-2039-1\",\"source\":\"saved\",\"day\":0}"),expected));
    }
    @Test void negativeAnswerTextWithoutNativeOutcomeCannotSatisfyMissingSource()throws Exception {
        var result=json("{\"traceId\":\"trace\",\"runtimeStatus\":\"partial\",\"answer\":\"slot3 does not exist\"}");
        var expected=json("{\"evidence_policy\":\"missing_source\",\"semester_code\":\"2038-2039-1\",\"draft_slot\":3}");
        var receipt=json("{\"trace_id\":\"trace\",\"read_outcomes\":[],\"active_source_refs\":[],\"active_candidate_count\":0,\"valid_row_refs\":[]}");
        assertThrows(AssertionError.class,()->AgentAcceptanceEvidence.assertExpected(result,expected,receipt,json("{}")));
    }
    @Test void nativeMissingDraftPassesWithoutReadingAnAlternativeTimetable()throws Exception {
        var result=json("{\"traceId\":\"trace\",\"runtimeStatus\":\"partial\"}");
        var expected=json("{\"evidence_policy\":\"missing_source\",\"semester_code\":\"2038-2039-1\",\"draft_slot\":3}");
        var receipt=json("{\"trace_id\":\"trace\",\"active_candidate_count\":0,\"valid_row_refs\":[],\"active_source_refs\":[],\"read_outcomes\":[{\"tool\":\"read_timetable\",\"arguments\":{\"semester_code\":\"2038-2039-1\",\"source\":\"draft\",\"draft_slot\":3},\"result\":{\"status\":\"empty\",\"error\":{\"code\":\"draft_not_found\"}}}]}");
        assertDoesNotThrow(()->AgentAcceptanceEvidence.assertExpected(result,expected,receipt,json("{}")));
    }
    @Test void anUnrelatedResetCannotValidateTheRequestedIdentity()throws Exception {
        var result=json("{\"traceId\":\"trace\",\"runtimeStatus\":\"clarify\"}");
        var expected=json("{\"evidence_policy\":\"unresolved_identity\",\"semester_code\":\"2038-2039-1\",\"entity_type\":\"class\",\"complete_query\":\"unknown-full-name\"}");
        var receipt=(com.fasterxml.jackson.databind.node.ObjectNode)json("{\"trace_id\":\"trace\",\"active_candidate_count\":0,\"valid_row_refs\":[],\"active_source_refs\":[],\"identity_guards\":[{\"semester_code\":\"2038-2039-1\",\"entity_type\":\"class\",\"query\":\"unknown-full-name\"}],\"read_outcomes\":[{\"result\":{\"scope\":{\"semester_code\":\"2038-2039-1\"},\"facts\":{\"authority_reset\":false,\"resolution\":{\"type\":\"class\",\"query\":\"unknown-full-name\",\"status\":\"ambiguous\"}}}},{\"result\":{\"scope\":{\"semester_code\":\"other\"},\"facts\":{\"authority_reset\":true}}}]}");
        assertThrows(AssertionError.class,()->AgentAcceptanceEvidence.assertExpected(result,expected,receipt,json("{}")));
        ((com.fasterxml.jackson.databind.node.ObjectNode)receipt.path("read_outcomes").get(0).path("result").path("facts")).put("authority_reset",true);
        assertDoesNotThrow(()->AgentAcceptanceEvidence.assertExpected(result,expected,receipt,json("{}")));
        receipt.put("active_candidate_count",1);
        assertThrows(AssertionError.class,()->AgentAcceptanceEvidence.assertExpected(result,expected,receipt,json("{}")));
    }

}
