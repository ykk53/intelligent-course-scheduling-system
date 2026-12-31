package com.icss.backend.modules.agent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.service.AgentConversationMemoryService;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentMemoryStateTest {
    final ObjectMapper mapper=new ObjectMapper();final MemoryRepositoryFixture repository=new MemoryRepositoryFixture();
    AgentConversationMemoryService memory=new AgentConversationMemoryService(mapper,repository);
    @BeforeEach void identity(){var actor=new UserSession();actor.setUserId(1L);actor.setRoles(Set.of("ADMIN"));AuthContext.set(actor);}
    @AfterEach void clear(){AuthContext.clear();}
    @Test void aFreshServiceRestoresUnknownFieldsStateAndHistory() {
        memory.execute("s","2038-2039-1",()->{memory.updateState("s",Map.of("future",Map.of("v",7),"pending_intent","teacher_schedule"));memory.appendExchange("s","查询教师","请补学期");return null;});
        var fresh=new AgentConversationMemoryService(mapper,repository);
        assertTrue(fresh.stateJson("s").contains("future"));assertTrue(fresh.chatHistoryText("s").contains("查询教师"));
    }
    @Test void changingSemesterClearsTaskMessagesAndProviderId() {
        memory.execute("s","2038-2039-1",()->{memory.updateState("s",Map.of("teacher_name","张三"));memory.appendExchange("s","旧输入","旧回答");memory.updateProviderConversationId("s","old-provider");return null;});
        memory.execute("s","2040-2041-1",()->{assertTrue(memory.scopeChanged());assertFalse(memory.stateJson("s").contains("张三"));assertEquals("",memory.chatHistoryText("s"));assertEquals("",memory.providerConversationId("s"));return null;});
    }
    @Test void firstSemesterCompletionKeepsThePendingEntity() {
        memory.execute("s","",()->{memory.updateState("s",Map.of("task",Map.of("teacher_name","张三","phase","collecting")));return null;});
        memory.execute("s","2038-2039-1",()->{assertFalse(memory.scopeChanged());assertTrue(memory.stateJson("s").contains("张三"));return null;});
    }
    @Test void anotherUserCannotReadTheSameSessionName() {
        memory.execute("s","2038-2039-1",()->{memory.appendExchange("s","private","answer");return null;});
        var other=new UserSession();other.setUserId(2L);AuthContext.set(other);
        assertEquals("",memory.chatHistoryText("s"));assertFalse(memory.stateJson("s").contains("private"));
    }
    @Test void resetFencesAnOldRequestAndReleasesItsLeaseWithoutOverwritingReset() {
        assertThrows(BusinessException.class,()->memory.execute("s","2038-2039-1",()->{
            memory.updateState("s",Map.of("stale","must-not-save"));memory.clear("s");return null;
        }));
        assertFalse(memory.stateJson("s").contains("must-not-save"));
        memory.execute("s","2038-2039-1",()->null);
    }
    @Test void failedTurnIsNotSavedAndCanBeRetried() {
        assertThrows(IllegalArgumentException.class,()->memory.execute("s","2038-2039-1",()->{memory.appendExchange("s","failed","turn");throw new IllegalArgumentException();}));
        assertEquals("",memory.chatHistoryText("s"));memory.execute("s","2038-2039-1",()->null);
    }
    @Test void cancellationDiscardsOldReferentsAndProviderContext() {
        memory.execute("s","2038-2039-1",()->{memory.appendExchange("s","把张三的课改时间","旧备选");memory.updateProviderConversationId("s","remote-old");memory.forgetTaskContext("s");return null;});
        assertEquals("",memory.chatHistoryText("s"));assertEquals("",memory.providerConversationId("s"));assertTrue(memory.stateJson("s").contains("cancelled"));
    }
    @Test void historyIsBoundedAndMutationRequiresALease() {
        assertThrows(IllegalStateException.class,()->memory.updateState("s",Map.of("x",1)));
        memory.execute("s","2038-2039-1",()->{for(int i=0;i<50;i++)memory.appendExchange("s","question-"+i,"answer-"+i);return null;});
        assertFalse(memory.chatHistoryText("s").contains("question-0\n"));assertTrue(memory.chatHistoryText("s").contains("question-49"));
        assertEquals(40,repository.find(1,"s").orElseThrow().messages().split("\\\"role\\\"").length-1);
    }
}
