package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.service.CourseService;
import com.icss.backend.modules.course.util.*;
import com.icss.backend.modules.course.util.CourseTaskExcelParser.ParsedCourseTaskRow;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.optimization.OptimizationTimetable;
import com.icss.backend.modules.schedule.requirements.RequirementSet;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import com.icss.backend.modules.schedule.solver.ScheduleSolveOptions;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

/** The only entities created during inspection live in memory. No business transactions are rolled back to simulate a trial. */
@Service
class ImportWorkspace {
    record Batch(List<ParsedCourseTaskRow> rows,Map<Integer,String> rejected,Map<Integer,String> outsideTrial) {
        Batch {
            outsideTrial=outsideTrial==null?Map.of():new TreeMap<>(outsideTrial);
        }
        List<ParsedCourseTaskRow> trialRows(){
            return rows.stream().filter(row->!outsideTrial.containsKey(row.getSourceRow())).toList();
        }
    }
    record Historical(String course,String teacher,String groupName,String day,int period,int span) {
        List<String> key(){return List.of(course,teacher,groupName);}
    }
    record History(String semester,List<Historical> rows) {}
    record Frozen(Snapshot problem,History history) {}
    private final JdbcTemplate db;
    private final CourseTaskExcelParser parser;
    private final CourseService courses;
    private final CourseRepository records;
    private final RequirementContextService contexts;

    ImportWorkspace(JdbcTemplate db,CourseTaskExcelParser parser,CourseService courses,CourseRepository records,RequirementContextService contexts){
        this.db=db;this.parser=parser;this.courses=courses;this.records=records;this.contexts=contexts;
    }
    Batch read(MultipartFile file,boolean excludeInternationalStudents,boolean autoFillCampusByGrade,String campusGrade){
        String name=Objects.toString(file.getOriginalFilename(),"");
        if(file.isEmpty() || file.getSize()>8*1024*1024 || !name.matches("(?i)[^/\\\\]{1,200}\\.xlsx?"))
            throw invalid("请选择 8 MB 以内的 xls 或 xlsx 文件");
        var errors=new TreeMap<Integer,String>();
        try(var input=file.getInputStream();var workbook=WorkbookFactory.create(input)){
            var parsed=parser.inspect(workbook,errors,excludeInternationalStudents,autoFillCampusByGrade,campusGrade);
            return new Batch(parsed.rows(),errors,Map.of());
        }catch(BusinessException ex){throw ex;}
        catch(Exception ex){throw invalid("无法读取教学任务表，请检查格式、内容或加密状态");}
    }
    private Map<String,List<Long>> teachers(){
        var result=new TreeMap<String,List<Long>>(String.CASE_INSENSITIVE_ORDER);
        db.query("SELECT name,id FROM teacher WHERE is_active=1 ORDER BY id",rs->{
            result.computeIfAbsent(rs.getString(1).trim(),ignored->new ArrayList<>()).add(rs.getLong(2));
        });
        return result;
    }
    Batch inspect(Batch input,ScheduleRules rules){
        var teachers=teachers();
        var issues=new TreeMap<>(input.rejected());
        var outside=new TreeMap<Integer,String>();
        var rows=courses.normalizeImport(input.rows());
        for(var row:rows){
            var course=new Course();
            course.setCourseName(row.getCourseName());
            course.setTaskTimeText(row.getTaskTimeText());
            String name=Objects.toString(row.getTeacherName(),"").trim();
            String reason=null;
            if(!WeeklyScheduleScope.includes(course))reason="系统自动不参排";
            else if(name.isBlank() || name.equalsIgnoreCase("unknown"))reason="导入后请补充任课教师";
            else if(teachers.getOrDefault(name,List.of()).size()>1)reason="请核对同名教师";
            else if(java.util.stream.IntStream.rangeClosed(1,rules.totalPeriods()).noneMatch(start->rules.isLegalStart(start,row.getLessonCount())))
                reason="超出连课上限，导入后请手动设置不参排或调整课时";
            else if(TaskTimeSupport.occurrences(row.getTaskTimeText()).stream().anyMatch(t->!rules.isLegalStart(t.start(),t.span())))
                reason="请核对上课时间与分段规则";
            if(reason!=null)outside.put(row.getSourceRow(),reason+" · "+row.getCourseName());
        }
        if(rows.size()>1200)throw invalid("有效课块超过 1200 个，请缩小范围");
        return new Batch(rows,issues,outside);
    }
    Map<String,Object> impact(long semester,Batch batch){
        var result=new LinkedHashMap<String,Object>();
        result.put("replaceCourses",count("SELECT COUNT(*) FROM course WHERE semester_id=? AND is_active=1 AND public_import_id IS NULL",semester));
        result.put("preservePublic",count("SELECT COUNT(*) FROM course WHERE semester_id=? AND is_active=1 AND public_import_id IS NOT NULL",semester));
        result.put("savedPositions",count("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=?",semester));
        result.put("lessons",count("SELECT COUNT(*) FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id WHERE t.semester_id=?",semester));
        result.put("exports",count("SELECT COUNT(*) FROM export_record WHERE semester_id=?",semester));
        result.put("plans",count("SELECT COUNT(*) FROM schedule_plan WHERE semester_id=?",semester));
        result.put("drafts",count("SELECT COUNT(*) FROM schedule_draft WHERE semester_id=?",semester));
        result.put("outsideTrial",batch.outsideTrial());
        result.put("trialCount",batch.trialRows().size());
        result.put("accepted",batch.rows().size());result.put("rejected",batch.rejected());
        var names=batch.rows().stream().collect(Collectors.groupingBy(ParsedCourseTaskRow::getCourseName,TreeMap::new,
                Collectors.mapping(ParsedCourseTaskRow::getSourceRow,Collectors.toCollection(TreeSet::new))));
        names.values().removeIf(rows->rows.size()<2);
        result.put("repeatedCourses",names);
        result.put("rows",batch.rows());
        return result;
    }
    private int count(String query,long id){return db.queryForObject(query,Integer.class,id);}
    Object apply(long semester,Batch batch){
        courses.replaceValidatedTasks(semester,batch.rows());
        int actual=count("SELECT COUNT(*) FROM course WHERE semester_id=? AND is_active=1 AND public_import_id IS NULL",semester);
        int mapped=count("SELECT COUNT(DISTINCT t.course_id) FROM teaching_task t JOIN course c ON c.id=t.course_id JOIN teaching_task_class x ON x.teaching_task_id=t.id WHERE t.semester_id=? AND c.public_import_id IS NULL",semester);
        if(actual!=batch.rows().size() || mapped!=actual)throw invalid("教学任务回读数量不符，已回滚");
        return Map.of("imported",actual,"mapped",mapped,"excluded",batch.rejected().size(),"published",false);
    }

    Frozen freeze(Semester semester,Batch batch){
        var ctx=contexts.load(semester,null);
        var teachers=teachers();
        var classes=new TreeMap<String,Long>(String.CASE_INSENSITIVE_ORDER);
        var facts=new ArrayList<TaskFact>();
        var positions=new ArrayList<PlacementDTO>();
        var requested=new TreeSet<Long>();
        var locked=new TreeSet<Long>();
        long id=0;
        // New teachers are persisted by CourseService only on confirmation.
        long provisionalTeacher=-1L;
        for(var r:batch.trialRows()){
            if(!teachers.containsKey(r.getTeacherName().trim()))
                teachers.put(r.getTeacherName().trim(),List.of(provisionalTeacher--));
            id++;
            var groups=groups(classes,r.getClassGroups());
            facts.add(new TaskFact(id,id,r.getCourseName(),r.getSubjectCode(),r.getTeachingClass(),r.getTeacherName(),
                    teachers.get(r.getTeacherName().trim()).get(0),r.getCampus(),true,r.getLessonCount(),groups,r.getWeeksText(),null,
                    false,null,null,null,false,r.getTaskTimeText(),r.getTaskHourType()));
            var times=TaskTimeSupport.occurrences(r.getTaskTimeText());
            if(times.isEmpty())requested.add(id);
            else {
                var t=times.get(0);
                place(positions,id,groups,t.day(),t.start(),t.span());
                locked.add(id);
            }
        }
        var preserved=db.queryForList("""
                SELECT DISTINCT m.course_id,m.day,m.start_unit,m.span_units FROM manual_schedule_entry m
                JOIN course c ON c.id=m.course_id WHERE m.semester_id=? AND c.public_import_id IS NOT NULL
                """,semester.getId());
        for(var c:records.findBySemesterIdAndIsActive(semester.getId(),1)){
            if(!c.isPublicCourse())continue;
            id++;
            var groups=groups(classes,List.of(c.getClassGroup().split(";")));
            var teacher=teachers.get(Objects.toString(c.getTeacherName(),""));
            facts.add(new TaskFact(id,id,c.getCourseName(),c.getSubjectCode(),c.getTeachingClass(),Objects.toString(c.getTeacherName(),""),
                    teacher==null?null:teacher.get(0),c.getCampus(),false,c.getDefaultLessonCount(),groups,c.getWeeksText(),c.getLocation(),
                    false,c.getPublicImportId(),c.getPublicDay(),c.getPublicStartUnit(),true,null,null));
            var saved=preserved.stream().filter(p->c.getId().equals(p.get("course_id"))).toList();
            if(saved.size()>1)throw invalid("公共课有多个已保存位置，无法唯一复用");
            if(saved.isEmpty() && !c.isImportPositionLocked())requested.add(id);
            else {
                if(saved.isEmpty())place(positions,id,groups,c.getPublicDay(),c.getPublicStartUnit(),c.getDefaultLessonCount());
                else {
                    var p=saved.get(0);
                    place(positions,id,groups,OptimizationTimetable.DAYS.indexOf(p.get("day"))+1,
                            ((Number)p.get("start_unit")).intValue(),((Number)p.get("span_units")).intValue());
                }
                locked.add(id);
            }
        }
        if(id>1200)throw invalid("含公共课在内超过 1200 个课块");
        var request=new Prepare("import",UUID.randomUUID().toString(),semester.getCode(),Mode.INSERT,classes.firstKey(),
                requested,locked,true,1200,60000L,"",null);
        var snapshot=new Snapshot(VERSION,request,new Baselines(positions,positions,List.of(),List.of(),null,false,contexts.hash(positions)),
                ctx.timeRules(),ctx.timeRules(),facts,
                ctx.slots().stream().map(t->new Slot(t.getId(),t.getDayOfWeek(),t.getPeriodNumber())).toList(),
                ctx.preferences().stream().map(p->new Preference(p.getTeacher().getId(),p.getDayOfWeek(),p.getPeriodLabel(),p.getPreferenceLevel())).toList(),
                RequirementSet.EMPTY,RequirementSet.EMPTY,new ScheduleSolveOptions(),List.of(),List.of(),List.of(),null,null,null,0,null);
        return new Frozen(snapshot,history(semester));
    }
    private static Map<String,Long> groups(Map<String,Long> all,List<String> names){
        Map<String,Long> local=new TreeMap<>();
        for(String n:names)local.put(n,all.computeIfAbsent(n,k->all.size()+1L));
        return local;
    }
    private static void place(List<PlacementDTO> list,long id,Map<String,Long> groups,int day,int start,int span){
        for(String name:groups.keySet()){
            var p=new PlacementDTO();p.setCourseId(id);p.setClassName(name);
            p.setDay(OptimizationTimetable.DAYS.get(day-1));p.setStartUnit(start);p.setSpan(span);list.add(p);
        }
    }
    private History history(Semester current){
        var codes=db.queryForList("SELECT code FROM semester WHERE deleted_at IS NULL AND start_date<? ORDER BY start_date DESC,id DESC LIMIT 1",
                String.class,current.getStartDate());
        if(codes.isEmpty())return new History("",List.of());
        String code=codes.get(0);
        var rows=db.query("""
                SELECT c.course_name,COALESCE(c.teacher_name,''),m.class_name,m.day,m.start_unit,m.span_units
                FROM manual_schedule_entry m JOIN semester s ON m.semester_id=s.id JOIN course c ON c.id=m.course_id
                WHERE s.code=? ORDER BY m.id
                """,(r,n)->new Historical(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getInt(5),r.getInt(6)),code);
        if(rows.isEmpty())rows=db.query("""
                SELECT h.course_name,COALESCE(h.teacher_name,''),h.class_group,h.day_of_week,h.start_unit,h.span_units
                FROM historical_timetable_entry h JOIN semester s ON h.semester_id=s.id
                WHERE s.code=? AND h.file_id=(SELECT MAX(file_id) FROM historical_timetable_entry WHERE semester_id=s.id) ORDER BY h.id
                """,(r,n)->new Historical(r.getString(1),r.getString(2),r.getString(3),"周"+"一二三四五六日".charAt(r.getInt(4)-1),r.getInt(5),r.getInt(6)),code);
        return new History(code,rows);
    }
    static Map<String,Object> compare(History previous,List<Historical> now){
        var old=previous.rows().stream().collect(Collectors.groupingBy(Historical::key));
        var counts=now.stream().collect(Collectors.groupingBy(Historical::key,Collectors.counting()));
        int same=0,changed=0;
        var details=new ArrayList<Map<String,Object>>();
        for(var p:now){
            var matches=old.getOrDefault(p.key(),List.of());
            String state;
            if(matches.isEmpty())state="未匹配";
            else if(matches.size()!=1 || counts.get(p.key())!=1)state="同名多条";
            else if(matches.get(0).equals(p)){state="相同";same++;}
            else {state="变化";changed++;}
            details.add(Map.of("position",p,"result",state,"previous",matches.size()==1?matches:List.of()));
        }
        var missing=previous.rows().stream().filter(p->!counts.containsKey(p.key()) || counts.get(p.key())!=1 || old.get(p.key()).size()!=1).toList();
        return Map.of("semester",previous.semester(),"same",same,"changed",changed,"unmatched",now.size()-same-changed,
                "positions",details,"unmappedHistory",missing);
    }
    static Object report(Frozen source,Snapshot solved){
        var rows=solved.candidates().get(0).placements().stream().map(p->{
            var task=solved.catalog().get(Math.toIntExact(p.getCourseId()-1));
            return new Historical(task.name(),task.teacherName(),p.getClassName(),p.getDay(),p.getStartUnit(),p.getSpan());
        }).toList();
        return compare(source.history(),rows);
    }
}
