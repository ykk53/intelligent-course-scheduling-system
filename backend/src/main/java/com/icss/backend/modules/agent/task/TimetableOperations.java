package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.service.PublicCourseImportService;
import com.icss.backend.modules.course.util.*;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.service.ReportService;
import com.icss.backend.modules.report.util.HistoricalTimetableParser;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.optimization.OptimizationTimetable;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.agent.task.Operation.*;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

@Service
class TimetableOperations {
    private final CourseRepository courses;
    private final PublicCourseImportService publicCourses;
    private final PublicCourseExcelParser publicParser;
    private final HistoricalTimetableParser historyParser;
    private final ReportService history;
    private final ScheduleDraftService drafts;
    private final ScheduleService schedules;
    private final ScheduleRuleService rules;
    private final ManualScheduleEntryRepository saved;
    private final JdbcTemplate db;

    TimetableOperations(CourseRepository courses,PublicCourseImportService publicCourses,PublicCourseExcelParser publicParser,
            HistoricalTimetableParser historyParser,ReportService history,ScheduleDraftService drafts,ScheduleService schedules,
            ScheduleRuleService rules,ManualScheduleEntryRepository saved,JdbcTemplate db){
        this.courses=courses;this.publicCourses=publicCourses;this.publicParser=publicParser;this.historyParser=historyParser;
        this.history=history;this.drafts=drafts;this.schedules=schedules;this.rules=rules;this.saved=saved;this.db=db;
    }
    List<Option> targets(Action action,String code){
        if(action==Action.PUBLIC_DELETE){
            var status=publicCourses.status(code);
            return status==null?List.of():List.of(new Option(status.id(),status.fileName()));
        }
        return db.query("""
                SELECT c.id,CONCAT_WS(' · ',c.course_name,c.class_group) FROM course c JOIN semester s ON s.id=c.semester_id
                WHERE s.code=? AND c.is_active=1 AND (c.public_import_id IS NOT NULL OR COALESCE(c.task_time_text,'')<>'') ORDER BY c.id
                """,(r,n)->new Option(r.getLong(1),r.getString(2)),code);
    }
    String identify(MultipartFile file){
        String name=Objects.toString(file.getOriginalFilename(),"");
        if(file.isEmpty() || file.getSize()>8*1024*1024 || !name.matches("(?i)[^/\\\\]{1,200}\\.xlsx?"))throw invalid("请上传 8 MB 以内的 Excel 工作簿");
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(file.getBytes()));}
        catch(Exception ex){throw invalid("工作簿读取失败");}
    }
    Change upload(Form f,Semester semester,MultipartFile file){
        String fingerprint=identify(file),code=semester.getCode();
        try(var stream=file.getInputStream();var book=WorkbookFactory.create(stream)){
            var preview=new LinkedHashMap<String,Object>();
            preview.put("fileName",file.getOriginalFilename());preview.put("sha256",fingerprint);
            if(f.action()==Action.HISTORY_IMPORT){
                if(semester.getNeedsSchedule()==1)throw invalid("请先在工作台切换到历史学期");
                var parsed=historyParser.parse(book);
                if(parsed.entries().isEmpty())throw invalid("未识别到历史课表内容，不能覆盖");
                preview.put("rows",parsed.entries());
                return new Change(Map.of("replaceHistory",db.queryForObject("SELECT COUNT(*) FROM historical_timetable_entry WHERE semester_id=?",Integer.class,semester.getId())),
                        preview,unused->history.importHistoricalTimetable(file,code));
            }
            if(publicCourses.status(code)!=null)throw invalid("当前已有公共课记录，请先独立预览并确认删除");
            var names=courses.findBySemesterIdAndIsActive(semester.getId(),1).stream()
                    .filter(c->!c.isPublicCourse() && c.getCourseCode()!=null &&
                            (c.getCourseCode().startsWith(semester.getId()+"-") || c.getCourseCode().startsWith("IMPORT-")))
                    .map(Course::getCourseName).toList();
            if(names.isEmpty())throw invalid("请先导入教学任务表");
            boolean exclude=Boolean.parseBoolean(f.value("excludeInternationalStudents","true"));
            var parsed=publicParser.parseWorkbook(book,exclude,names);
            if(parsed.entries().isEmpty())throw invalid("没有可导入的公共课");
            preview.put("rows",parsed.entries());preview.put("filtered",parsed.filteredEntries());
            return new Change(exclude?"排除留学生课程及教学任务同名课程":"仅排除教学任务同名课程",preview,unused->publicCourses.importFile(file,code,exclude));
        }catch(BusinessException ex){throw ex;}
        catch(Exception ex){throw invalid("无法解析工作簿");}
    }
    Change prepare(Form f,Semester semester){
        String code=semester.getCode();
        if(f.action()==Action.PUBLIC_DELETE){
            var batch=publicCourses.status(code);
            if(batch==null || batch.id()!=f.id())throw invalid("公共课批次不存在");
            return new Change(batch,"删除批次、公共课及关联排课记录",unused->{
                publicCourses.delete(code,batch.id());
                return Map.of("deleted",batch.id());
            });
        }
        if(f.action()==Action.IMPORT_LOCK){
            var c=courses.findById(f.id()).filter(x->x.getSemesterId().equals(semester.getId()) && x.isImportedCourse() && x.getIsActive()==1)
                    .orElseThrow(()->invalid("请选择导入课程"));
            boolean locked=f.bool("locked");
            return new Change(Map.of("course",c.getCourseName(),"id",f.id(),"locked",c.isImportPositionLocked()),Map.of("locked",locked),unused->{
                publicCourses.setLock(code,c.getId(),c.isImportPositionLocked(),locked);
                return Map.of("locked",courses.findById(f.id()).orElseThrow().isImportPositionLocked());
            });
        }
        var positions=positions(semester);
        if(f.action()==Action.DRAFT_DELETE || f.action()==Action.DRAFT_SAVE){
            int slot=f.number("slot");
            if(slot<1 || slot>3)throw invalid("请选择草稿位置 1 至 3");
            var previous=drafts.list(code).get(slot-1);
            if(f.action()==Action.DRAFT_DELETE){
                if(previous.id()==null)throw invalid("草稿位置为空");
                return new Change(previous,"删除草稿",unused->{
                    drafts.delete(code,slot,previous.id(),previous.version());
                    return Map.of("deleted",slot);
                });
            }
            var request=new ScheduleDraftSaveRequest();
            request.setSemester(code);request.setName(f.field("name"));request.setExpectedVersion(previous.version());
            request.setExpectedDraftId(previous.id());request.setPlacements(positions);request.setSourceTaskId(semester.getScheduleSourceTaskId());
            return new Change(previous,Map.of("slot",slot,"name",request.getName(),"positions",positions),
                    unused->drafts.save(code,slot,request));
        }
        var all=courses.findBySemesterIdAndIsActive(semester.getId(),1).stream().collect(Collectors.toMap(Course::getId,x->x));
        var c=all.get(f.id());
        if(c==null || !WeeklyScheduleScope.includes(c) || c.isPublicCourse() || c.isImportPositionLocked())
            throw invalid("课程不参排、锁定或不属于当前学期");
        var before=positions.stream().filter(p->p.getCourseId()==f.id()).toList();
        positions.removeAll(before);
        if(f.action()==Action.POSITION_SAVE){
            int day=f.number("day"),period=f.number("period");
            if(day<1 || day>5 || period<1 || period>18)throw invalid("请检查星期和起始节次");
            for(String group:c.getClassGroup().split(";")){
                var p=new PlacementDTO();p.setCourseId(c.getId());p.setClassName(group.trim());
                p.setStartUnit(period);p.setDay(OptimizationTimetable.DAYS.get(day-1));
                p.setSpan(before.isEmpty()?c.getDefaultLessonCount():before.get(0).getSpan());
                if(!before.isEmpty())p.setRoomName(before.get(0).getRoomName());
                positions.add(p);
            }
        }else if(before.isEmpty())throw invalid("该课程尚未排入课表");
        var snapshot=rules.getSavedRules(semester);
        var checked=ManualScheduleValidator.validate(positions,all,semester.getId(),snapshot);
        var request=new ScheduleSaveRequest();request.setSemester(code);request.setPlacements(checked);
        request.setSourceTaskId(semester.getScheduleSourceTaskId());request.setRulesVersion(snapshot.version());
        return new Change(Map.of("course",c.getCourseName(),"positions",before),
                Map.of("scope","仅修改已保存课表，不发布","positions",checked.stream().filter(p->p.getCourseId()==f.id()).toList()),
                unused->{
                    schedules.saveSchedule(request);
                    return Map.of("course",c.getCourseName(),"positions",positions(semester).stream().filter(p->p.getCourseId()==f.id()).toList());
                });
    }
    private List<PlacementDTO> positions(Semester semester){
        var rows=new ArrayList<PlacementDTO>();
        for(var e:saved.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId())){
            var p=new PlacementDTO();p.setCourseId(e.getCourseId());p.setClassName(e.getClassName());p.setRoomName(e.getRoomName());
            p.setDay(e.getDay());p.setStartUnit(e.getStartUnit());p.setSpan(e.getSpanUnits());rows.add(p);
        }
        return rows;
    }
}
