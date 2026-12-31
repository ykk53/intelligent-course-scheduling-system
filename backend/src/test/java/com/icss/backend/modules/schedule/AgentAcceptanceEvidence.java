package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Versioned native-only acceptance oracle. Never part of the runtime artifact. */
final class AgentAcceptanceEvidence {
    private AgentAcceptanceEvidence() { }
    static final ObjectMapper MAPPER=new ObjectMapper();
    static boolean scopeMatches(JsonNode scope,JsonNode expected) {
        if(!scope.isObject() || !scope.path("semester_code").isTextual())return false;
        for(String key:List.of("semester_code","source","draft_slot","class_name","teacher_name","course_name","course_id","plan_id","plan_version"))
            if(expected.hasNonNull(key) && !expected.path(key).equals(scope.path(key)))return false;
        if(expected.hasNonNull("day")) {
            if(!expected.path("day").isIntegralNumber() || expected.path("day").asInt()<0 || expected.path("day").asInt()>7)return false;
            var day=scope.path("day");
            if(!day.isIntegralNumber() || day.asInt()<0 || day.asInt()>7 || day.asInt()!=0 && day.asInt()!=expected.path("day").asInt())return false;
        }
        String kind=scope.path("source").asText();
        if(kind.equals("latest_plan"))return scope.path("plan_id").isIntegralNumber() && scope.path("plan_id").asLong()>0 && scope.path("plan_version").isIntegralNumber() && scope.path("plan_version").asInt()>0 && scope.path("plan_status").asText().equals("published");
        return kind.equals("saved")?(!scope.hasNonNull("draft_slot") || scope.path("draft_slot").isIntegralNumber() && scope.path("draft_slot").asInt()==0)
                :kind.equals("draft") && scope.path("draft_slot").isIntegralNumber() && scope.path("draft_slot").asInt()>=1 && scope.path("draft_slot").asInt()<=3;
    }
    static List<JsonNode> outcomes(JsonNode receipt) {
        List<JsonNode> values=new ArrayList<>();for(var item:receipt.path("read_outcomes"))values.add(item);return values;
    }
    static boolean active(JsonNode receipt,String ref) {
        if(ref==null || ref.isBlank())return false;
        for(var item:receipt.path("active_source_refs"))if(ref.equals(item.asText()))return true;return false;
    }
    private static boolean realRead(JsonNode result,JsonNode receipt) {
        return Set.of("ok","empty").contains(result.path("status").asText()) && active(receipt,result.path("source_ref").asText())
                && (result.path("facts").path("placements").isArray() || result.path("facts").path("analysis").isObject())
                && result.path("facts").path("total_matching").isIntegralNumber();
    }
    private static List<JsonNode> readResults(JsonNode receipt) {
        List<JsonNode> values=new ArrayList<>();for(var outcome:outcomes(receipt)) {
            String tool=outcome.path("tool").asText();var result=outcome.path("result");
            if(Set.of("read_timetable","analyze_timetable").contains(tool) && realRead(result,receipt))values.add(result);
            if(tool.equals("compare_timetables"))for(String side:List.of("left","right")) {
                var child=result.path("facts").path(side);if(realRead(child,receipt))values.add(child);
            }
        }return values;
    }
    static void assertExpected(JsonNode result,JsonNode expected,JsonNode receipt,JsonNode privateFinal) {
        assertTrue(receipt.isObject(),"Missing trace-bound Java native receipt");
        assertEquals(result.path("traceId").asText(),receipt.path("trace_id").asText(),"Wrong request receipt");
        assertTrue(receipt.path("active_candidate_count").isIntegralNumber(),"Missing native candidate authority state");
        assertEquals(0,receipt.path("active_candidate_count").asInt(),"Read-only case retained candidate authority");
        assertFalse(result.hasNonNull("pendingAction"),"Read-only acceptance cannot create a preview");
        assertTrue(privateFinal.path("action_proposal").isMissingNode() || privateFinal.path("action_proposal").isNull(),"Unexpected proposal");
        for(var item:receipt.path("observations"))assertFalse(item.path("tool").asText().equals("check_change_candidates") && item.path("result").path("status").asText().equals("ok"),"Read-only case registered an action candidate");
        String policy=expected.path("evidence_policy").asText("business_read");
        if(policy.equals("missing_source")){missingSource(result,expected,receipt);return;}
        if(policy.equals("unresolved_identity")){unresolved(result,expected,receipt);return;}
        assertEquals("business_read",policy,"Unsupported evidence policy must fail");
        var reads=readResults(receipt);
        boolean required=expected.path("requires_business_evidence").asBoolean() || expected.hasNonNull("source") || expected.hasNonNull("sources") || expected.hasNonNull("day");
        if(!required)return;
        if(expected.path("sources").isArray()) {
            boolean pair=false;
            for(var item:outcomes(receipt))if(item.path("tool").asText().equals("compare_timetables")) {
                var value=item.path("result");var facts=value.path("facts");
                if(!facts.path("comparison_available").asBoolean() || !facts.path("same_filter_scope").asBoolean())continue;
                var sides=List.of(facts.path("left"),facts.path("right"));boolean all=true;
                for(var wanted:expected.path("sources")) {
                    var scope=MAPPER.createObjectNode();expected.fields().forEachRemaining(entry->{if(!Set.of("sources","metric","direction","requires_business_evidence","evidence_policy").contains(entry.getKey()))scope.set(entry.getKey(),entry.getValue());});
                    if(wanted.isTextual())scope.put("source",wanted.asText());else wanted.fields().forEachRemaining(entry->scope.set(entry.getKey(),entry.getValue()));
                    if(sides.stream().noneMatch(side->realRead(side,receipt) && scopeMatches(side.path("scope"),scope)))all=false;
                }
                if(!all)continue;
                if(expected.hasNonNull("metric")) {
                    String metric=expected.path("metric").asText(),direction=expected.path("direction").asText();boolean advised=false;
                    for(var advice:privateFinal.path("advice"))if(advice.path("kind").asText().equals("prefer_metric")) {
                        assertEquals(metric,advice.path("metric").asText(),"Advice changed explicit objective");assertEquals(direction,advice.path("direction").asText(),"Advice reversed objective");
                        for(var proof:receipt.path("active_evidence"))if(proof.path("kind").asText().equals("compare_timetables") && contains(value.path("evidence_refs"),proof.path("evidence_ref").asText()) && proof.path("evidence_ref").asText().equals(advice.path("evidence_ref").asText()))
                            for(var row:facts.path("metric_comparisons"))if(row.path("metric").asText().equals(metric) && row.path("left").isIntegralNumber() && row.path("right").isIntegralNumber())advised=true;
                    }assertTrue(advised,"Missing advice tied to requested actual paired metric");
                }pair=true;
            }assertTrue(pair,"No single valid native comparison satisfies both requested scopes");return;
        }
        if(expected.hasNonNull("course_name")) {
            var focus=privateFinal.path("fact_row_refs");
            if(focus.isArray() && !focus.isEmpty()) {
                for(var ref:focus) {
                    assertTrue(contains(receipt.path("valid_row_refs"),ref.asText()),"Stale or fabricated display row");boolean found=false;
                    for(var read:reads)for(var row:read.path("facts").path("placements"))if(ref.asText().equals(row.path("row_ref").asText())) {
                        var scope=expected.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)scope).remove("course_name");
                        for(String entity:List.of("class_name","teacher_name","course_id"))if(expected.hasNonNull(entity) && !expected.path(entity).equals(read.path("scope").path(entity))) {
                            assertEquals(expected.path(entity),row.path(entity),"Selected row does not prove requested entity");
                            ((com.fasterxml.jackson.databind.node.ObjectNode)scope).remove(entity);
                            for(var analysis:reads)if(analysis.path("facts").path("analysis").isObject()
                                    && analysis.path("source_version").equals(read.path("source_version")) && analysis.path("scope").equals(read.path("scope"))) {
                                var metrics=analysis.path("facts").path("analysis");
                                assertEquals(1,metrics.path("classCount").asInt(-1),"Broad class aggregate is not row-equivalent");
                                assertEquals(1,metrics.path("courseCount").asInt(-1),"Broad course aggregate is not row-equivalent");
                                assertEquals(analysis.path("facts").path("total_matching").asInt(-2),metrics.path("itemCount").asInt(-1),"Incomplete aggregate is not row-equivalent");
                            }
                        }
                        assertTrue(scopeMatches(read.path("scope"),scope),"Selected row belongs to wrong source");
                        assertEquals(expected.path("course_name").asText(),row.path("course_name").asText(),"Selected unrelated course");found=true;
                    }assertTrue(found,"Display reference has no frozen native row");
                }return;
            }
        }
        assertTrue(reads.stream().anyMatch(read->scopeMatches(read.path("scope"),expected)),"No single valid scope satisfies requested filters");
    }
    private static boolean contains(JsonNode values,String ref){for(var value:values)if(ref.equals(value.asText()))return true;return false;}
    private static void noSubstitute(JsonNode receipt) {
        assertTrue(receipt.path("active_candidate_count").isIntegralNumber(),"Missing native candidate authority state");
        assertEquals(0,receipt.path("active_candidate_count").asInt(),"Unresolved/missing target retained an action candidate");
        assertTrue(readResults(receipt).isEmpty(),"Missing/unresolved target was replaced with timetable content");
        assertTrue(receipt.path("valid_row_refs").isEmpty(),"Unresolved target retained usable rows");
    }
    private static void missingSource(JsonNode result,JsonNode expected,JsonNode receipt) {
        assertTrue(Set.of("answer","partial","clarify").contains(result.path("runtimeStatus").asText()));noSubstitute(receipt);
        String code=expected.path("semester_code").asText();int slot=expected.path("draft_slot").asInt();boolean proved=false;
        for(var item:outcomes(receipt)) {
            var args=item.path("arguments");var value=item.path("result");
            if(code.equals(args.path("semester_code").asText()) && args.path("source").asText().equals("draft") && args.path("draft_slot").asInt()==slot
                    && value.path("error").path("code").asText().equals("draft_not_found"))proved=true;
            if(item.path("tool").asText().equals("list_timetable_sources") && value.path("status").asText().equals("ok")
                    && code.equals(value.path("scope").path("semester_code").asText()) && !value.path("truncated").asBoolean()
                    && value.path("facts").path("sources").isArray()) {
                boolean current=false;for(var proof:value.path("evidence_refs"))for(var active:receipt.path("active_evidence"))if(proof.asText().equals(active.path("evidence_ref").asText()))current=true;
                boolean present=false;for(var source:value.path("facts").path("sources"))if(source.path("source").asText().equals("draft") && source.path("draft_slot").asInt()==slot)present=true;
                if(current && !present)proved=true;
            }
        }assertTrue(proved,"No native missing-source outcome or complete active catalog proves requested absence");
    }
    private static void unresolved(JsonNode result,JsonNode expected,JsonNode receipt) {
        assertEquals("clarify",result.path("runtimeStatus").asText());noSubstitute(receipt);
        String code=expected.path("semester_code").asText(),type=expected.path("entity_type").asText(),query=expected.path("complete_query").asText();
        boolean guard=false,reset=false,resolution=false;
        for(var item:receipt.path("identity_guards"))if(code.equals(item.path("semester_code").asText()) && type.equals(item.path("entity_type").asText()) && query.equals(item.path("query").asText()))guard=true;
        for(var item:outcomes(receipt)) {
            var value=item.path("result");var resolved=value.path("facts").path("resolution");
            if(code.equals(value.path("scope").path("semester_code").asText()) && type.equals(resolved.path("type").asText())
                    && query.equals(resolved.path("query").asText()) && Set.of("ambiguous","not_found").contains(resolved.path("status").asText())) {
                resolution=true;if(value.path("facts").path("authority_reset").asBoolean())reset=true;
            }
            for(var source:List.of(value,value.path("facts").path("left"),value.path("facts").path("right"))) {
                var ref=source.path("source_ref");if(code.equals(source.path("scope").path("semester_code").asText()) && ref.isTextual())assertFalse(active(receipt,ref.asText()),"Prior same-semester source survived identity reset");
            }
        }
        assertTrue(guard && reset && resolution,"Missing complete-query native resolution, guard or authority reset");
    }
}
