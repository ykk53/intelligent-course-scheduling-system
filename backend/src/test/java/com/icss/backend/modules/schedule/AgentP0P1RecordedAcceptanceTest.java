package com.icss.backend.modules.schedule;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
class AgentP0P1RecordedAcceptanceTest {
 @Test
 @EnabledIfEnvironmentVariable(named = "ICSS_AGENT_ACCEPTANCE_RECEIPTS", matches = ".+")
 void originalBrowserNativeReceiptsCoverAllNewSourcesWithoutCallingTheModelAgain()throws Exception{
  var mapper=new ObjectMapper();var path=Path.of(System.getenv("ICSS_AGENT_ACCEPTANCE_RECEIPTS"));
  var captured=mapper.readTree(Files.readString(path.resolve("p0p1-browser-results.json")));assertEquals(12,captured.path("answers").size());assertTrue(captured.path("failures").isEmpty());
  for(var answer:captured.path("answers")){
   var result=answer.path("response").path("data");String trace=result.path("traceId").asText(),kind=answer.path("kind").asText();
   var receipt=mapper.readTree(Files.readString(path.resolve("native-"+trace+".json")));var submitted=mapper.readTree(Files.readString(path.resolve("review-"+trace+".json"))).path("final");
   assertEquals(0,receipt.path("active_candidate_count").asInt(-1));assertFalse(result.hasNonNull("pendingAction"));
   if(Set.of("conversation","guard_dialogue","correct","cancel").contains(kind)){assertFalse(receipt.path("tool_attempted").asBoolean(true));assertTrue(receipt.path("read_outcomes").isEmpty());}
   if(Set.of("guard","guard_dialogue").contains(kind)){assertFalse(receipt.path("identity_guards").isEmpty());assertTrue(receipt.path("active_source_refs").isEmpty());}
   if(kind.equals("cancel")){assertTrue(receipt.path("identity_guards").isEmpty());assertTrue(result.path("stateUpdate").path("query_task").isEmpty());}
   if(kind.equals("correct")){assertEquals("你指的是哪个学年，例如 2025-2026-2？",result.path("answer").asText());assertEquals("验收教师",result.path("stateUpdate").path("query_task").path("teacher_name").asText());}
   if(Set.of("teacher","semester","plan","draft").contains(kind)){
    Map<String,Object> expected=new LinkedHashMap<>(Map.of("source",kind.equals("plan")?"latest_plan":kind.equals("draft")?"draft":"saved","semester_code",kind.equals("semester")?"2025-2026-2":"2038-2039-1"));
    if(kind.equals("semester"))expected.put("teacher_name","验收教师");if(kind.equals("draft"))expected.put("draft_slot",2);
    AgentAcceptanceEvidence.assertExpected(result,mapper.valueToTree(expected),receipt,submitted);
    if(kind.equals("plan")){boolean bound=false;for(var read:receipt.path("read_outcomes")){var r=read.path("result");if(r.path("scope").path("source").asText().equals("latest_plan") && r.path("scope").path("plan_version").asInt()==7 && r.path("facts").path("rules").path("version").asLong()==991)bound=true;}assertTrue(bound);}
   }
  }
 }
}
