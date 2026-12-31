package com.icss.backend.modules.course;

import com.icss.backend.common.exception.GlobalExceptionHandler;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.course.controller.PublicCourseImportController;
import com.icss.backend.modules.course.service.PublicCourseImportService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PublicCourseImportControllerTest {
    PublicCourseImportService service=mock(PublicCourseImportService.class);
    MockMvc mvc;
    @BeforeEach void setup() {
        var tokens=mock(JwtTokenService.class);
        for (String role:List.of("ADMIN","USER")) {
            var session=new UserSession();session.setUserId(1L);session.setUsername("public-import-test");session.setRoles(Set.of(role));
            when(tokens.parseToken(role)).thenReturn(session);
        }
        mvc=MockMvcBuilders.standaloneSetup(new PublicCourseImportController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).addInterceptors(new AuthInterceptor(tokens)).build();
    }
    @AfterEach void clear() { AuthContext.clear(); }
    @Test void readRequiresLoginButAllowsUser() throws Exception {
        mvc.perform(get("/api/public-courses").param("semester","2030-2031-1")).andExpect(jsonPath("$.code").value(4010));
        verifyNoInteractions(service);
        mvc.perform(get("/api/public-courses").param("semester","2030-2031-1").header("Authorization","Bearer USER"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).status("2030-2031-1");
    }
    @Test void uploadRequiresAdminAndPassesFileAndSemester() throws Exception {
        var file=new MockMultipartFile("file","public.xls","application/octet-stream",new byte[]{1});
        mvc.perform(multipart("/api/public-courses/import").file(file).param("semester","2030-2031-1"))
                .andExpect(jsonPath("$.code").value(4010));
        mvc.perform(multipart("/api/public-courses/import").file(file).param("semester","2030-2031-1").header("Authorization","Bearer USER"))
                .andExpect(jsonPath("$.code").value(4030));
        verifyNoInteractions(service);
        mvc.perform(multipart("/api/public-courses/import").file(file).param("semester","2030-2031-1").header("Authorization","Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).importFile(file,"2030-2031-1",true);
    }
    @Test void uploadPassesExplicitInternationalFilterOffAndRejectsInvalidFlag() throws Exception {
        var file=new MockMultipartFile("file","public.xls","application/octet-stream",new byte[]{1});
        mvc.perform(multipart("/api/public-courses/import").file(file).param("semester","2030-2031-1")
                .param("excludeInternationalStudents","false").header("Authorization","Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).importFile(file,"2030-2031-1",false);
        clearInvocations(service);
        mvc.perform(multipart("/api/public-courses/import").file(file).param("semester","2030-2031-1")
                .param("excludeInternationalStudents","invalid").header("Authorization","Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(service);
    }
    @Test void lockRequiresAdminAndExplicitBooleanState() throws Exception {
        String valid="{\"semester\":\"2030-2031-1\",\"courseId\":9,\"expectedLocked\":true,\"locked\":false}";
        for(String role:List.of("", "USER"))mvc.perform(post("/api/public-courses/lock").contentType(MediaType.APPLICATION_JSON).content(valid)
                .header("Authorization",role.isEmpty()?"":"Bearer "+role)).andExpect(jsonPath("$.code").value(role.isEmpty()?4010:4030));
        for(String invalid:List.of("{}",valid.replace(":9",":0"),valid.replace("true","null")))
            mvc.perform(post("/api/public-courses/lock").contentType(MediaType.APPLICATION_JSON).content(invalid).header("Authorization","Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(service);
        mvc.perform(post("/api/public-courses/lock").contentType(MediaType.APPLICATION_JSON).content(valid).header("Authorization","Bearer ADMIN"))
            .andExpect(jsonPath("$.code").value(0));verify(service).setLock("2030-2031-1",9L,true,false);
    }
    @Test void deleteRequiresAdminAndPositiveBatchId() throws Exception {
        String valid="{\"semester\":\"2030-2031-1\",\"importId\":9}";
        mvc.perform(post("/api/public-courses/delete").contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(jsonPath("$.code").value(4010));
        mvc.perform(post("/api/public-courses/delete").contentType(MediaType.APPLICATION_JSON).content(valid).header("Authorization","Bearer USER"))
                .andExpect(jsonPath("$.code").value(4030));
        for(String invalid:List.of("{}",valid.replace(":9",":0"),valid.replace("2030-2031-1"," "))) {
            mvc.perform(post("/api/public-courses/delete").contentType(MediaType.APPLICATION_JSON).content(invalid).header("Authorization","Bearer ADMIN"))
                    .andExpect(jsonPath("$.code").value(4001));
        }
        verifyNoInteractions(service);
        mvc.perform(post("/api/public-courses/delete").contentType(MediaType.APPLICATION_JSON).content(valid).header("Authorization","Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).delete("2030-2031-1",9L);
    }
}
