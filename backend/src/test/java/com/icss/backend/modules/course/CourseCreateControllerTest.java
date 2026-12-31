package com.icss.backend.modules.course;

import com.icss.backend.common.exception.GlobalExceptionHandler;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.course.controller.CourseController;
import com.icss.backend.modules.course.dto.CourseVO;
import com.icss.backend.modules.course.service.CourseService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CourseCreateControllerTest {
    CourseService service = mock(CourseService.class); MockMvc mvc;
    static final String VALID = "{\"name\":\"公共英语\",\"semesterCode\":\"2025-2026-2\",\"classGroup\":\"甲班\",\"duration\":32,\"lessonCount\":2}";
    @BeforeEach void setup() {
        var tokens = mock(JwtTokenService.class);
        for (String role : List.of("ADMIN", "USER")) {
            var session = new UserSession(); session.setUserId(1L); session.setUsername("course-create-test"); session.setRoles(Set.of(role));
            when(tokens.parseToken(role)).thenReturn(session);
        }
        mvc = MockMvcBuilders.standaloneSetup(new CourseController(service)).setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new AuthInterceptor(tokens)).build();
    }
    @AfterEach void clear() { AuthContext.clear(); }
    @Test void create_requiresLogin() throws Exception {
        mvc.perform(post("/api/courses").contentType(MediaType.APPLICATION_JSON).content(VALID)).andExpect(jsonPath("$.code").value(4010));
        verifyNoInteractions(service);
    }
    @Test void create_requiresAdmin() throws Exception {
        mvc.perform(post("/api/courses").header("Authorization", "Bearer USER").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(jsonPath("$.code").value(4030)); verifyNoInteractions(service);
    }
    @Test void create_adminCanCreateWithoutTeacher() throws Exception {
        CourseVO result = new CourseVO(); result.setId(9L); result.setName("公共英语"); when(service.create(any())).thenReturn(result);
        mvc.perform(post("/api/courses").header("Authorization", "Bearer ADMIN").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.id").value(9));
    }
    @Test void create_rejectsInvalidPayloadsBeforeService() throws Exception {
        for (String json : List.of("{}", VALID.replace("公共英语", "  "), VALID.replace("32", "0"),
                VALID.replace("\"lessonCount\":2", "\"lessonCount\":19"),
                VALID.replace("\"lessonCount\":2", "\"lessonCount\":2,\"requestId\":\"invalid\""))) {
            mvc.perform(post("/api/courses").header("Authorization", "Bearer ADMIN").contentType(MediaType.APPLICATION_JSON).content(json))
                    .andExpect(jsonPath("$.code").value(4001));
        }
        verifyNoInteractions(service);
    }

    @Test void import_defaultsToExcludingInternationalStudentsAndAcceptsExplicitOff() throws Exception {
        var file = new org.springframework.mock.web.MockMultipartFile("file", "tasks.xlsx", "application/octet-stream", new byte[]{1});
        mvc.perform(multipart("/api/courses/import").file(file).param("semester", "2026-2027-2")
                .header("Authorization", "Bearer ADMIN")).andExpect(jsonPath("$.code").value(0));
        verify(service).importCourseTask(file, "2026-2027-2", true, true, "26");
        mvc.perform(multipart("/api/courses/import").file(file).param("semester", "2026-2027-2")
                .param("excludeInternationalStudents", "false").header("Authorization", "Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).importCourseTask(file, "2026-2027-2", false, true, "26");
        mvc.perform(multipart("/api/courses/import").file(file).param("semester", "2026-2027-2")
                .param("autoFillCampusByGrade", "false").header("Authorization", "Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).importCourseTask(file, "2026-2027-2", true, false, "26");
    }

    @Test void import_passesConfiguredCampusGrade() throws Exception {
        var file = new org.springframework.mock.web.MockMultipartFile("file", "tasks.xlsx", "application/octet-stream", new byte[]{1});
        mvc.perform(multipart("/api/courses/import").file(file).param("semester", "2027-2028-1")
                .param("campusGrade", "27").header("Authorization", "Bearer ADMIN"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).importCourseTask(file, "2027-2028-1", true, true, "27");
    }

    @Test void import_requiresAdminEvenWhenExclusionIsDisabled() throws Exception {
        mvc.perform(multipart("/api/courses/import")
                .file(new org.springframework.mock.web.MockMultipartFile("file", "tasks.xlsx", "application/octet-stream", new byte[]{1}))
                .param("semester", "2026-2027-2").param("excludeInternationalStudents", "false")
                .header("Authorization", "Bearer USER")).andExpect(jsonPath("$.code").value(4030));
        verifyNoInteractions(service);
    }
}
