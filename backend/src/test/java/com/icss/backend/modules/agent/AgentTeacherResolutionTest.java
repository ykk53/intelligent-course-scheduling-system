package com.icss.backend.modules.agent;

import com.icss.backend.modules.agent.service.EntityResolutionService;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.repository.TeacherRepository;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentTeacherResolutionTest {
    Teacher teacher(String name) {var value=new Teacher();value.setName(name);return value;}
    @Test void registeredNameEndingWithTitleWinsBeforeSuffixRemoval() {
        var repository=mock(TeacherRepository.class);
        when(repository.findByIsActive(1)).thenReturn(List.of(teacher("验收教师"),teacher("验收"),teacher("陈老师"),teacher("陈")));
        var resolver=new EntityResolutionService(repository,null,null);
        for(String name:List.of("验收教师","陈老师")) {
            var result=resolver.resolveWithinSemester("teacher",name,"2038-2039-1");
            assertEquals("resolved",result.getStatus());assertEquals(name,result.getCanonicalName());
        }
        assertEquals("验收教师",resolver.resolve("teacher","验收教师老师",null).getCanonicalName());
    }
    @Test void addressSuffixStillWorksAndDuplicateFullNamesRemainAmbiguous() {
        var repository=mock(TeacherRepository.class);
        when(repository.findByIsActive(1)).thenReturn(List.of(teacher("张三"),teacher("验收教师"),teacher("验收教师")));
        var resolver=new EntityResolutionService(repository,null,null);
        assertEquals("张三",resolver.resolve("teacher","张三老师",null).getCanonicalName());
        assertEquals("ambiguous",resolver.resolve("teacher","验收教师",null).getStatus());
        assertEquals("not_found",resolver.resolve("teacher","",null).getStatus());
    }
    @Test void v3NeverSilentlyDeletesANameCharacterOrTitleWhenFullRegisteredNameDoesNotMatch() {
        var repository=mock(TeacherRepository.class);
        when(repository.findByIsActive(1)).thenReturn(List.of(teacher("张三")));
        var resolver=new EntityResolutionService(repository,null,null);
        for(String name:List.of("张三甲","张三老师")) {
            var result=resolver.resolveWithinSemester("teacher",name,"2038-2039-1");
            assertEquals("ambiguous",result.getStatus());assertNull(result.getCanonicalName());
            assertEquals("张三",result.getCandidates().get(0).getName());
        }
        assertEquals("张三",resolver.resolveWithinSemester("teacher","张三","2038-2039-1").getCanonicalName());
    }
}
