package com.icss.backend.modules.agent;

import com.icss.backend.modules.agent.service.EntityResolutionService;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.entity.ClassGroup;
import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentClassResolutionTest {
    final ClassGroupRepository groups=mock(ClassGroupRepository.class);
    final SemesterRepository semesters=mock(SemesterRepository.class);
    final EntityResolutionService resolver=new EntityResolutionService(null,groups,semesters);
    AgentClassResolutionTest() {
        var semester=new Semester();semester.setId(1L);semester.setCode("2038-2039-1");
        when(semesters.findByCode("2038-2039-1")).thenReturn(Optional.of(semester));
    }
    ClassGroup group(String name) {var value=new ClassGroup();value.setClassName(name);value.setClassCode(name);return value;}
    @Test void classSpellingAcceptsParenthesesAndSpacesButPreservesQualifierAndAmbiguity() {
        when(groups.findBySemesterId(1L)).thenReturn(List.of(group("计算机（师范）241"),group("计算机241")));
        for(String spelling:List.of("计算机师范241","计算机 (师范) 241")) {
            var result=resolver.resolveWithinSemester("class",spelling,"2038-2039-1");
            assertEquals("resolved",result.getStatus());assertEquals("计算机（师范）241",result.getCanonicalName());
        }
        assertEquals("计算机241",resolver.resolveWithinSemester("class","计算机241","2038-2039-1").getCanonicalName());
        assertNotEquals("resolved",resolver.resolveWithinSemester("class","计算机师241","2038-2039-1").getStatus());
        when(groups.findBySemesterId(1L)).thenReturn(List.of(group("计算机（师范）241"),group("计算机（师）范241")));
        assertEquals("ambiguous",resolver.resolveWithinSemester("class","计算机师范241","2038-2039-1").getStatus());
    }
    @Test void fragmentOffersRealCandidateWithoutSilentlyChoosingItOrChangingLegacyResolution() {
        when(groups.findBySemesterId(1L)).thenReturn(List.of(group("验收241")));
        var result=resolver.resolveWithinSemester("class","241","2038-2039-1");
        assertEquals("ambiguous",result.getStatus());assertNull(result.getCanonicalName());
        assertEquals(1,result.getCandidates().size());assertEquals("验收241",result.getCandidates().get(0).getName());
        assertEquals("resolved",resolver.resolveWithinSemester("class","验收241","2038-2039-1").getStatus());
        assertEquals("not_found",resolver.resolve("class","241","2038-2039-1").getStatus());
        verify(groups,never()).findAll();
    }
    @Test void ambiguousCandidatesRemainScopedAndOversizedFragmentsRequireAFullName() {
        when(groups.findBySemesterId(1L)).thenReturn(List.of(group("甲验收241"),group("乙验收241")));
        assertEquals(2,resolver.resolveWithinSemester("class","241","2038-2039-1").getCandidates().size());
        when(groups.findBySemesterId(1L)).thenReturn(java.util.stream.IntStream.range(0,21).mapToObj(i->group("专业"+i+"验收241")).toList());
        var result=resolver.resolveWithinSemester("class","241","2038-2039-1");
        assertEquals("not_found",result.getStatus());assertTrue(result.getCandidates().isEmpty());assertTrue(result.getNote().contains("20"));
        verify(groups,never()).findAll();
    }
    @Test void addedOrMissingCharacterMustNotSilentlyResolveToAnotherRegisteredClassInV3() {
        when(groups.findBySemesterId(1L)).thenReturn(List.of(group("验收241")));
        for(String name:List.of("验收241乙","验收24")) {
            var result=resolver.resolveWithinSemester("class",name,"2038-2039-1");
            assertEquals("ambiguous",result.getStatus());assertNull(result.getCanonicalName());
            assertEquals("验收241",result.getCandidates().get(0).getName());
        }
        assertEquals("resolved",resolver.resolve("class","验收241乙","2038-2039-1").getStatus(),"Legacy behavior is explicit, not used by v3");
    }
}
