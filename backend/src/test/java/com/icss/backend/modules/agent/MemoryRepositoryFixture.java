package com.icss.backend.modules.agent;

import com.icss.backend.modules.agent.repository.AgentConversationRepository;
import com.icss.backend.common.exception.BusinessException;
import java.util.*;
import java.util.function.Supplier;
import static org.mockito.Mockito.mock;

/** Test store for exercising request state logic; production uses the JDBC repository. */
class MemoryRepositoryFixture extends AgentConversationRepository {
    @Override public <T> T guardedCommit(Snapshot row,java.util.function.Supplier<T> operation){return guarded(row,operation);}
    final Map<String,Snapshot> rows=new HashMap<>();
    MemoryRepositoryFixture(){super(null,mock(org.springframework.transaction.PlatformTransactionManager.class));}
    private String key(long actor,String session){return actor+":"+session;}
    @Override public synchronized Optional<Snapshot> find(long actor,String session){return Optional.ofNullable(rows.get(key(actor,session)));}
    @Override public synchronized Snapshot acquire(long actor,String session) {
        Snapshot old=rows.getOrDefault(key(actor,session),new Snapshot(actor,session,"","{}","[]","",0,null));
        if(old.token()!=null)throw new BusinessException(4090,"busy");
        Snapshot row=new Snapshot(actor,session,old.semester(),old.state(),old.messages(),old.provider(),old.version(),UUID.randomUUID().toString());rows.put(key(actor,session),row);return row;
    }
    @Override public synchronized <T>T guarded(Snapshot row,Supplier<T> operation) {
        Snapshot actual=rows.get(key(row.actor(),row.session()));
        if(actual.version()!=row.version() || !Objects.equals(actual.token(),row.token()))throw new BusinessException(4091,"stale");return operation.get();
    }
    @Override public synchronized void assertActive(Snapshot row) {guarded(row,()->null);}
    @Override public synchronized void save(Snapshot row,String semester,String state,String messages,String provider){rows.put(key(row.actor(),row.session()),new Snapshot(row.actor(),row.session(),semester,state,messages,provider,row.version()+1,null));}
    @Override public synchronized void release(Snapshot row){Snapshot old=rows.get(key(row.actor(),row.session()));if(Objects.equals(old.token(),row.token()))rows.put(key(row.actor(),row.session()),new Snapshot(old.actor(),old.session(),old.semester(),old.state(),old.messages(),old.provider(),old.version(),null));}
    @Override public synchronized boolean cancel(Snapshot row){
        Snapshot old=rows.get(key(row.actor(),row.session()));
        if(old==null || old.version()!=row.version() || !Objects.equals(old.token(),row.token()))return false;
        rows.put(key(row.actor(),row.session()),new Snapshot(old.actor(),old.session(),old.semester(),old.state(),old.messages(),old.provider(),old.version()+1,null));return true;
    }
    @Override public synchronized void reset(long actor,String session,Runnable cleanup){Snapshot old=rows.get(key(actor,session));if(old!=null)rows.put(key(actor,session),new Snapshot(actor,session,"","{}","[]","",old.version()+1,null));cleanup.run();}
}
