package com.icss.backend.modules.agent.task;

import com.icss.backend.modules.course.dto.*;
import com.icss.backend.modules.course.service.*;
import com.icss.backend.modules.report.dto.SemesterSettings;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.service.SemesterService;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.system.service.SystemSettingsService;
import jakarta.validation.Validator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.icss.backend.modules.agent.task.Operation.*;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

@Service
class AcademicOperations {
    private final JdbcTemplate db;
    private final CourseService courses;
    private final CourseDeletionService deletion;
    private final TeacherPreferenceService preferences;
    private final ScheduleExclusionService exclusions;
    private final TheoryLabBindingService bindings;
    private final SemesterService semesters;
    private final SystemSettingsService settings;
    private final Validator validator;

    AcademicOperations(JdbcTemplate db,CourseService courses,CourseDeletionService deletion,
            TeacherPreferenceService preferences,ScheduleExclusionService exclusions,TheoryLabBindingService bindings,
            SemesterService semesters,SystemSettingsService settings,Validator validator){
        this.db=db;this.courses=courses;this.deletion=deletion;this.preferences=preferences;
        this.exclusions=exclusions;this.bindings=bindings;this.semesters=semesters;this.settings=settings;this.validator=validator;
    }
    private <T> T checked(T data){
        validator.validate(data).stream().findFirst().ifPresent(v->{throw invalid(v.getPropertyPath()+" "+v.getMessage());});
        return data;
    }
    Change prepare(Form f,Semester semester){
        String code=semester.getCode();
        return switch(f.action()){
            case COURSE_CREATE,COURSE_UPDATE -> course(f,semester);
            case COURSE_DELETE -> {
                var ids=List.of(f.id());
                var preview=deletion.preview(new CourseDeleteRequest(code,ids,null));
                yield new Change(preview,"删除课程及关联排课记录",unused->{
                    deletion.delete(new CourseDeleteRequest(code,ids,preview.version()));
                    return Map.of("deleted",ids);
                });
            }
            case PREFERENCE -> {
                var old=preferences.getSettings(code,f.id());
                var choice=checked(new TeacherPreferenceSettings.Slot(f.number("day"),f.number("period"),f.number("preference")));
                if(choice.period()>old.rules().totalPeriods())throw invalid("节次超出当前规则");
                var slots=new ArrayList<>(old.slots());
                slots.removeIf(x->x.dayOfWeek()==choice.dayOfWeek() && x.period()==choice.period());
                if(choice.preference()!=0)slots.add(choice);
                var request=checked(new TeacherPreferenceRequest(code,f.id(),old.version(),slots));
                yield new Change(old,choice,unused->preferences.saveSettings(request));
            }
            case PARTICIPATION -> {
                if(courses.detail(f.id()).isPublicCourse())throw invalid("公共课不允许修改参排范围");
                var old=exclusions.getSettings(code);
                var target=old.courses().stream().filter(c->c.courseId()==f.id() && !c.automatic()).findFirst()
                        .orElseThrow(()->invalid("没有可手动设置的课程"));
                boolean excluded=f.bool("excluded");
                var ids=old.courses().stream().filter(c->!c.automatic() && (c.courseId()==f.id()?excluded:c.excluded()))
                        .map(ScheduleExclusionSettings.ExcludedCourse::courseId).toList();
                var request=checked(new ScheduleExclusionRequest(ids,old.version()));
                yield new Change(target,excluded?"排除并移除已保存位置":"恢复参排",unused->exclusions.updateSettings(code,request)
                        .courses().stream().filter(c->c.courseId()==f.id()).findFirst().orElseThrow());
            }
            case BINDING -> {
                var old=bindings.getSettings(code);
                var previous=old.courses().stream().filter(x->x.theoryCourseId()==f.id()).findFirst()
                        .orElseThrow(()->invalid("请指定有效的理论课编号"));
                var options=old.courses().stream().map(x->x.theoryCourseId()==f.id()?
                        new TheoryLabBindingRequest.CourseOption(f.id(),f.number("theoryUnits",x.theoryUnits()),
                                f.number("labUnits",x.labUnits()),f.bool("separate",!x.bound()),f.bool("differentDay",x.differentDay())):
                        new TheoryLabBindingRequest.CourseOption(x.theoryCourseId(),x.theoryUnits(),x.labUnits(),!x.bound(),x.differentDay())).toList();
                var request=checked(new TheoryLabBindingRequest(null,old.version(),options));
                yield new Change(previous,options.stream().filter(o->o.theoryCourseId()==f.id()).findFirst().orElseThrow(),
                        unused->bindings.updateSettings(code,request).courses().stream().filter(x->x.theoryCourseId()==f.id()).findFirst().orElseThrow());
            }
            case RULES -> {
                var old=settings.getSettings();
                var counts=old.periodCounts();
                var request=checked(new ScheduleRules(new ScheduleRules.PeriodCounts(f.number("morning",counts.morning()),
                        f.number("afternoon",counts.afternoon()),f.number("evening",counts.evening())),
                        f.bool("overlap",old.allowCourseOverlap()),f.bool("cross",old.allowCrossPeriod()),old.version(),
                        f.fields().containsKey("minutes")?Integer.valueOf(f.number("minutes")):old.solveTimeLimitMinutes()));
                yield new Change(old,request,unused->settings.updateSettings(request));
            }
            case SEMESTER_CREATE,SEMESTER_CURRENT,SEMESTER_VISIBILITY,SEMESTER_DELETE -> semester(f);
            default -> throw invalid("不支持该操作");
        };
    }
    private Change semester(Form f){
        var old=semesters.list();
        long version=old.version();
        if(f.action()==Action.SEMESTER_CREATE){
            int year=f.number("year");
            var request=checked(new SemesterSettings.Create(year,year+1,f.number("term"),version));
            return new Change(old.currentSemesterCode(),request,unused->semesters.create(request));
        }
        var item=old.semesters().stream().filter(x->x.id()==f.id()).findFirst().orElseThrow(()->invalid("学期不存在"));
        return switch(f.action()){
            case SEMESTER_CURRENT -> new Change(old.currentSemesterCode(),item,unused->semesters.setCurrent(item.id(),version));
            case SEMESTER_VISIBILITY -> new Change(item,Map.of("hidden",f.bool("hidden")),
                    unused->semesters.setVisibility(item.id(),new SemesterSettings.Visibility(f.bool("hidden"),version)));
            case SEMESTER_DELETE -> new Change(item,"删除学期，保留底层记录",unused->semesters.delete(item.id(),version));
            default -> throw invalid("学期操作无效");
        };
    }
    private Change course(Form f,Semester semester){
        boolean create=f.action()==Action.COURSE_CREATE;
        CourseVO old=create?new CourseVO():courses.detail(f.id());
        if(!create && (!semester.getCode().equals(old.getSemesterCode()) || old.isPublicCourse() || old.isTaskScheduled()
                || db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM manual_schedule_entry WHERE course_id=?) OR
                    EXISTS(SELECT 1 FROM teaching_task t JOIN lesson l ON l.teaching_task_id=t.id WHERE t.course_id=?) OR
                    EXISTS(SELECT 1 FROM teaching_task t JOIN schedule_plan_item p ON p.teaching_task_id=t.id WHERE t.course_id=?)
                """,Boolean.class,f.id(),f.id(),f.id())))
            throw invalid("只能修改本学期尚未排入课表的普通课程");
        var request=new CourseSaveRequest();
        request.setName(f.value("name",old.getName()));request.setClassGroup(f.value("classGroup",old.getClassGroup()));
        request.setTeacher(f.value("teacher",old.getTeacher()));request.setLocation(f.value("location",old.getLocation()));
        request.setWeeks(f.value("weeks",create?"1-16":old.getWeeks()));
        request.setDuration(create?f.number("duration"):f.number("duration",old.getDuration()));
        request.setLessonCount(create?f.number("lessonCount"):f.number("lessonCount",Objects.requireNonNullElse(old.getLessonCount(),1)));
        request.setSemesterCode(semester.getCode());
        if(create)request.setCourseCode(f.value("courseCode",""));
        checked(request);
        if(request.getTeacher()!=null && !request.getTeacher().isBlank() &&
                db.queryForObject("SELECT COUNT(*) FROM teacher WHERE name=? AND is_active=1",Integer.class,request.getTeacher())!=1)
            throw invalid("任课教师未登记或重名，请先核对教师");
        return new Change(create?"未登记":old,request,unused->{
            var saved=create?courses.create(request):courses.update(f.id(),request);
            courses.synchronizePendingTask(saved.getId());
            return courses.detail(saved.getId());
        });
    }
}
