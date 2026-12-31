package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.service.AgentConversationMemoryService;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Unit boundary checks; actual DB action rollback is a separate isolated live gate. */
class AgentCommitBoundaryTest {
    final MemoryRepositoryFixture repository=new MemoryRepositoryFixture();
    final AgentConversationMemoryService memory=new AgentConversationMemoryService(new ObjectMapper(),repository);
    @BeforeEach void identity(){var actor=new UserSession();actor.setUserId(1L);actor.setRoles(Set.of("ADMIN"));AuthContext.set(actor);}
    @AfterEach void clear(){AuthContext.clear();}
    @Test void callbacksRunInOrderAfterPreparationAndBeforeSavedStateAndReturnProjection() {
        var order=new ArrayList<String>();
        var result=memory.execute("s","2038-2039-1",()->{
            Map<String,Object> response=new LinkedHashMap<>();
            memory.beforeCommit(()->{order.add("action");response.put("action","server-owned");});
            memory.beforeCommit(()->{order.add("state");memory.updateState("s",response);memory.appendExchange("s","request","preview ready");});
            assertTrue(order.isEmpty());assertFalse(memory.state("s").containsKey("action"));
            return response;
        });
        assertEquals(List.of("action","state"),order);assertEquals("server-owned",result.get("action"));
        assertEquals("server-owned",memory.state("s").get("action"));assertTrue(memory.chatHistoryText("s").contains("preview ready"));
    }
    @Test void resetOrRequestFailureBeforeCommitNeverRunsPreparedAction() {
        var count=new AtomicInteger();
        assertThrows(BusinessException.class,()->memory.execute("s","2038-2039-1",()->{
            memory.beforeCommit(count::incrementAndGet);memory.clear("s");return null;
        }));
        assertEquals(0,count.get());
        assertThrows(IllegalArgumentException.class,()->memory.execute("s","2038-2039-1",()->{
            memory.beforeCommit(count::incrementAndGet);throw new IllegalArgumentException();
        }));
        assertEquals(0,count.get());memory.execute("s","2038-2039-1",()->null);assertEquals(0,count.get());
    }
    @Test void callbackFailurePreventsStateSaveAndLaterCallbacksAndReleasesLease() {
        var count=new AtomicInteger();
        assertThrows(IllegalArgumentException.class,()->memory.execute("s","2038-2039-1",()->{
            memory.beforeCommit(()->{memory.updateState("s",Map.of("prepared","not saved"));throw new IllegalArgumentException();});
            memory.beforeCommit(count::incrementAndGet);return null;
        }));
        assertEquals(0,count.get());assertFalse(memory.state("s").containsKey("prepared"));
        memory.execute("s","2038-2039-1",()->null);
    }
    @Test void registrationRequiresLeaseIsBoundedAndCannotGrowDuringCommit() {
        assertThrows(IllegalStateException.class,()->memory.beforeCommit(()->{}));
        memory.execute("s","2038-2039-1",()->{
            for(int i=0;i<8;i++)memory.beforeCommit(()->{});
            assertThrows(BusinessException.class,()->memory.beforeCommit(()->{}));return null;
        });
        assertThrows(IllegalStateException.class,()->memory.execute("s","2038-2039-1",()->{
            memory.beforeCommit(()->memory.beforeCommit(()->{}));return null;
        }));
        memory.execute("s","2038-2039-1",()->null);
    }
}
