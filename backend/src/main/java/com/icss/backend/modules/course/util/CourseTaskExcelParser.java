package com.icss.backend.modules.course.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.dto.CourseImportFieldVO;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import org.apache.poi.ss.usermodel.*;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

@Component
public class CourseTaskExcelParser {
    private enum Field {
        NAME("courseName", "课程名称", true, "最多200字。", "课程名", "课程"),
        CLASSES("classGroups", "教学班组成", true, "多个班级用分号、逗号或换行分隔。默认整行排除含“留学生”的教学任务，可在排课设置中关闭。", "行政班", "行政班级", "班级", "班级名称", "班级组成"),
        HOURS("totalHours", "总学时", true, "也可仅提供任务总学时。有任务总学时列时只校验任务学时，连续节数按任务总学时÷实际上课周数四舍五入，至少1节；课程总学时仅保留有效展示值，空白或无效时展示任务学时。旧表无任务学时列时须为正整数，并沿用总学时或分项学时计算。", "课程总学时", "总课时", "学时"),
        TEACHER("teacherName", "教师姓名", false, "未指定教师的任务不作为同一教师检查冲突。", "姓名", "教师名称", "教师名", "任课教师", "教师", "授课教师", "主讲教师"),
        CODE("courseCode", "课程代码", true, "最多100字。", "课程编码", "课程编号"),
        WEEKS("weeks", "周次", false, "默认1-16周；支持1-16周、1,3,5周和单/双周标记", "上课周次", "起止周", "起始结束周", "起止周次"),
        SECTION("teachingClass", "教学班", true, "末尾A表示实验/实践课；保留来源标识用于理论实验配对。", "教学班名称"),
        SECTION_ID("teachingClassId", "教学班编号", false, "可缺列或留空。", "教学班代码", "教学班ID"),
        CAMPUS("campus", "校区", false, "支持下沙、仓前；无此列且开启按年级自动填充时，教学班组成含所设年级（默认26级）的填下沙，其余填仓前。有此列时以表内值为准，留空不填充。", "上课校区", "开课校区"),
        THEORY_HOURS("theoryHours", "课程理论总学时", false, "分项格式须提供理论列及实验/实践列；非A教学班按此列计算，空值按0学时。", "理论总学时", "理论学时"),
        EXPERIMENT_HOURS("experimentHours", "课程实验总学时", false, "A教学班按实验与实践两列之和计算；空值按0学时。", "实验总学时", "实验学时"),
        PRACTICE_HOURS("practiceHours", "课程实践总学时", false, "A教学班按实验与实践两列之和计算；空值按0学时。", "实践总学时", "实践学时"),
        LAB_HOURS("labHours", "课程实验/实践总学时", false, "无任务总学时列时，可替代独立实验、实践列；不能与这两列同时提供，空值按0学时。", "实验/实践总学时", "实验/实践学时"),
        TASK_HOURS("taskHours", "任务总学时", false, "提供此列时每行必填正整数，优先用于理论及A结尾实验/实践任务的连续节数计算，不使用课程总学时或分项学时替代。", "任务学时", "任务总课时"),
        TIME("taskTimeText", "上课时间", false, "可空；有值时按文件直接占位，节数以此列为准。支持星期一第1-2节{1-16周}，多段用分号分隔。", "已排课时间", "排课时间"),
        HOUR_TYPE("taskHourType", "学时类型", false, "理论、实验或实践；缺省兼容教学班末尾A识别。");

        final String key, label, description;
        final boolean required;
        final List<String> aliases;
        Field(String key, String label, boolean required, String description, String... aliases) {
            this.key=key;this.label=label;this.required=required;this.description=description;
            var names=new ArrayList<String>();names.add(label);names.addAll(List.of(aliases));this.aliases=List.copyOf(names);
        }
        boolean isHours() {
            return this == HOURS || this == TASK_HOURS || this == THEORY_HOURS || this == EXPERIMENT_HOURS
                    || this == PRACTICE_HOURS || this == LAB_HOURS;
        }
    }
    private static final int REQUIRED_COUNT=(int)Arrays.stream(Field.values()).filter(f->f.required).count();
    private static final Map<String,Field> ALIASES;
    private static final Pattern HOURS = Pattern.compile("[+]?([0-9]+)(?:\\.0+)?(?:学时|课时)?");
    private static final Pattern CLASS_YEAR = Pattern.compile("[0-9]+");
    private static final Pattern CAMPUS_GRADE = Pattern.compile("[0-9]{2}(?:[0-9]{2})?");
    private static final String DEFAULT_CAMPUS_GRADE = "26";
    private static final Pattern WEEK = Pattern.compile("([0-9]+)(?:[-~～—–至]([0-9]+))?周?(?:\\((单|双)(?:周)?\\))?");
    static {
        var aliases=new HashMap<String,Field>();
        for (Field field:Field.values()) for(String name:field.aliases) aliases.put(normalizeHeader(name),field);
        ALIASES=Map.copyOf(aliases);
    }

    public List<CourseImportFieldVO> fields() {
        return Arrays.stream(Field.values())
                .sorted(Comparator.comparing((Field f)->!f.required))
                .map(f->new CourseImportFieldVO(f.key,f.label,f.required,f.aliases,f.description)).toList();
    }

    private record Header(Sheet sheet, int row, Map<Field,Integer> columns, Set<Field> duplicates) {
        int requiredCount() { return (int)Arrays.stream(Field.values()).filter(f -> f.required && hasColumn(f, columns)).count(); }
        int rank() { return requiredCount()*100+columns.size(); }
    }

    public List<ParsedCourseTaskRow> parse(Workbook workbook) {
        return parse(workbook, true).rows();
    }

    public record ParseResult(List<ParsedCourseTaskRow> rows, int totalRows, int excludedRows) {}

    private static boolean hasColumn(Field field, Map<Field,Integer> columns) {
        return columns.containsKey(field) || field == Field.HOURS && columns.containsKey(Field.TASK_HOURS);
    }

    public ParseResult parse(Workbook workbook, boolean excludeInternationalStudents) {
        return parse(workbook, excludeInternationalStudents, true);
    }

    public ParseResult parse(Workbook workbook, boolean excludeInternationalStudents, boolean autoFillCampusByGrade) {
        return parse(workbook, excludeInternationalStudents, autoFillCampusByGrade, DEFAULT_CAMPUS_GRADE);
    }

    public ParseResult parse(Workbook workbook, boolean excludeInternationalStudents, boolean autoFillCampusByGrade, String campusGrade) {
        return parseRows(workbook,excludeInternationalStudents,autoFillCampusByGrade,campusGrade,null);
    }

    public ParseResult inspect(Workbook workbook,Map<Integer,String> errors) {
        return inspect(workbook,errors,true,true,DEFAULT_CAMPUS_GRADE);
    }

    public ParseResult inspect(Workbook workbook,Map<Integer,String> errors,boolean excludeInternationalStudents,
                               boolean autoFillCampusByGrade,String campusGrade) {
        return parseRows(workbook,excludeInternationalStudents,autoFillCampusByGrade,campusGrade,errors);
    }

    private ParseResult parseRows(Workbook workbook,boolean excludeInternationalStudents,boolean autoFillCampusByGrade,
                                  String campusGrade,Map<Integer,String> errors) {
        DataFormatter formatter=new DataFormatter(Locale.ROOT);
        Header header=findHeader(workbook,formatter);
        var missing=Arrays.stream(Field.values()).filter(f->f.required && !hasColumn(f, header.columns)).map(f->f.label).toList();
        if(!missing.isEmpty()) throw new BusinessException(4002,"缺少必要字段："+String.join("、",missing)+"；请按列名提供表头");
        if(!header.duplicates.isEmpty()) throw new BusinessException(4002,"重复的教学任务列："+String.join("、",header.duplicates.stream().map(f->f.label).toList())+"；同一字段只能提供一列");
        boolean taskHours = header.columns.containsKey(Field.TASK_HOURS);
        boolean splitHours = !taskHours && header.columns.keySet().stream()
                .anyMatch(f -> f.isHours() && f != Field.HOURS && f != Field.TASK_HOURS);
        if (splitHours) {
            if (!header.columns.containsKey(Field.THEORY_HOURS)
                    || (!header.columns.containsKey(Field.EXPERIMENT_HOURS)
                    && !header.columns.containsKey(Field.PRACTICE_HOURS) && !header.columns.containsKey(Field.LAB_HOURS))) {
                throw new BusinessException(4002, "分项学时格式须同时提供课程理论总学时及课程实验总学时、课程实践总学时中的至少一列（或课程实验/实践总学时）");
            }
            if (header.columns.containsKey(Field.LAB_HOURS)
                    && (header.columns.containsKey(Field.EXPERIMENT_HOURS) || header.columns.containsKey(Field.PRACTICE_HOURS))) {
                throw new BusinessException(4002, "课程实验/实践总学时不能与独立的课程实验总学时、课程实践总学时列同时提供");
            }
        }
        var evaluator=workbook.getCreationHelper().createFormulaEvaluator();
        List<ParsedCourseTaskRow> result=new ArrayList<>();
        int totalRows = 0;
        int excludedRows = 0;
        for(int rowNum=header.row+1;rowNum<=header.sheet.getLastRowNum();rowNum++) {
            int start=result.size();
            if(errors!=null && rowNum-header.row>5000) throw new BusinessException(4002,"工作台单次最多检查 5000 行");
            try {
            Row row=header.sheet.getRow(rowNum);if(row==null)continue;
            String classText = readText(row, header.columns.get(Field.CLASSES), formatter, evaluator, false);
            if (excludeInternationalStudents && normalize(classText).contains("留学生")) {
                totalRows++;
                if (errors != null) errors.put(rowNum+1,"按导入设置排除含留学生的教学任务");
                excludedRows++;
                continue;
            }
            var values=new EnumMap<Field,String>(Field.class);
            for(var entry:header.columns.entrySet()) {
                Field field = entry.getKey();
                if (taskHours && field.isHours() && field != Field.HOURS && field != Field.TASK_HOURS) continue;
                if (taskHours && field==Field.HOURS) {
                    try { values.put(field,readText(row,entry.getValue(),formatter,evaluator,true)); }
                    catch(BusinessException ignored) { values.put(field,""); } // Optional display-only field, never a calculation input.
                    continue;
                }
                values.put(field,readText(row,entry.getValue(),formatter,evaluator,field.isHours()));
            }
            if(values.values().stream().noneMatch(StringUtils::hasText))continue;
            totalRows++;
            int displayRow=rowNum+1;
            Field selectedHours = taskHours ? Field.TASK_HOURS : Field.HOURS;
            var empty=Arrays.stream(Field.values()).filter(f -> (f.required && f != Field.HOURS || f == selectedHours)
                    && !StringUtils.hasText(values.get(f))).map(f->f.label).toList();
            if(!empty.isEmpty())throw error(displayRow,"缺少必要字段值："+String.join("、",empty));
            String name=bounded(values.get(Field.NAME),200,displayRow,"课程名称");
            String teacher=bounded(values.getOrDefault(Field.TEACHER,""),100,displayRow,"教师姓名");
            String code=bounded(values.getOrDefault(Field.CODE,""),100,displayRow,"课程代码");
            String section=bounded(values.getOrDefault(Field.SECTION,""),255,displayRow,"教学班");
            String hourType;
            String taskTime=TaskTimeSupport.normalize(values.get(Field.TIME));
            try { hourType=TaskTimeSupport.type(values.get(Field.HOUR_TYPE));TaskTimeSupport.parse(taskTime); }
            catch(BusinessException error) { throw error(displayRow,error.getMessage()); }
            String weeks=values.getOrDefault(Field.WEEKS,"");
            weeks=StringUtils.hasText(weeks)?bounded(weeks,100,displayRow,"周次"):"1-16";
            int lessonHours = parseHours(values.get(selectedHours), displayRow, selectedHours);
            int totalHours = taskHours ? displayHours(values.get(Field.HOURS),lessonHours)
                    : parseHours(values.get(Field.HOURS),displayRow,Field.HOURS);
            if (splitHours) {
                var components = new EnumMap<Field,Integer>(Field.class);
                for (Field field : List.of(Field.THEORY_HOURS, Field.EXPERIMENT_HOURS, Field.PRACTICE_HOURS, Field.LAB_HOURS)) {
                    String value = values.get(field);
                    components.put(field, StringUtils.hasText(value) ? parseHours(value, displayRow, field) : 0);
                }
                // Keep the source total for display; only the selected component determines the block length.
                lessonHours = (hourType==null?TheoryLabBindingSupport.isExperimental(section):!hourType.equals("理论"))
                        ? components.get(Field.EXPERIMENT_HOURS) + components.get(Field.PRACTICE_HOURS) + components.get(Field.LAB_HOURS)
                        : components.get(Field.THEORY_HOURS);
            }
            int weekCount=parseWeekCount(weeks,displayRow);
            var classes=splitClassGroups(values.get(Field.CLASSES));
            if(classes.isEmpty())throw error(displayRow,"教学班组成不能为空");
            if(classes.stream().anyMatch(c->c.length()>100) || String.join(";",classes).length()>255)throw error(displayRow,"教学班组成过长：单个班级最多100字，合计最多255字");
            ParsedCourseTaskRow parsed=new ParsedCourseTaskRow();
            parsed.setCourseCode(buildUniqueCourseCode(code,values.get(Field.SECTION_ID),section,displayRow));
            parsed.setCourseName(name);parsed.setTeacherName(teacher);parsed.setSubjectCode(code);parsed.setTeachingClass(section);
            parsed.setTaskTimeText(taskTime);parsed.setTaskHourType(hourType);
            parsed.setCampus(!header.columns.containsKey(Field.CAMPUS) && autoFillCampusByGrade
                    ? inferCampus(classes, campusGrade) : parseCampus(values.getOrDefault(Field.CAMPUS,""),displayRow));
            parsed.setClassGroups(classes);parsed.setTotalHours(totalHours);parsed.setWeeksText(weeks);
            parsed.setLessonCount(Math.max(1,(int)Math.round((double)lessonHours/weekCount)));
            addOccurrences(result,parsed,displayRow);
            } catch(BusinessException ex) {
                if(errors==null)throw ex;
                result.subList(start,result.size()).clear();
                errors.put(rowNum+1,ex.getMessage());
            }
        }
        if(result.isEmpty() && errors==null)throw new BusinessException(4002, excludedRows > 0
                ? "排除留学生课程后没有可导入的教学任务，未修改原课程表；如需导入，请关闭“排除留学生课程”后重试"
                : "教学任务表中没有有效数据行");
        return new ParseResult(List.copyOf(result), totalRows, excludedRows);
    }

    private void addOccurrences(List<ParsedCourseTaskRow> result, ParsedCourseTaskRow row, int displayRow) {
        row.setSourceRow(displayRow);
        var times=TaskTimeSupport.occurrences(row.getTaskTimeText());
        if(times.isEmpty()) { result.add(row);return; }
        int index=0;
        for(var time:times) {
            if(time.day()>5)throw error(displayRow,"上课时间仅支持周一至周五");
            var occurrence=new ParsedCourseTaskRow();
            occurrence.setSourceRow(displayRow);
            occurrence.setCourseCode(row.getCourseCode()+"-T"+(++index));
            occurrence.setCourseName(row.getCourseName());occurrence.setSubjectCode(row.getSubjectCode());
            occurrence.setTeachingClass(row.getTeachingClass());occurrence.setTeacherName(row.getTeacherName());
            occurrence.setClassGroups(row.getClassGroups());occurrence.setCampus(row.getCampus());
            occurrence.setTotalHours(row.getTotalHours());occurrence.setTaskHourType(row.getTaskHourType());
            occurrence.setWeeksText(TaskTimeSupport.weeks(time.weeks()));occurrence.setLessonCount(time.span());
            occurrence.setTaskTimeText(TaskTimeSupport.text(time));result.add(occurrence);
        }
    }

    private String inferCampus(List<String> classes, String campusGrade) {
        var grade = StringUtils.hasText(campusGrade) ? normalize(campusGrade) : DEFAULT_CAMPUS_GRADE;
        if (!CAMPUS_GRADE.matcher(grade).matches())
            throw new BusinessException(4002, "按年级填充校区的年级须为2位或4位数字，如26或2026");
        // Accept both the short form (软工261) and the full year (2026级) for a two-digit grade.
        var prefixes = grade.length() == 4 ? List.of(grade, grade.substring(2)) : List.of(grade, "20" + grade);
        for (String className : classes) {
            var year = CLASS_YEAR.matcher(normalize(className));
            if (year.find() && prefixes.stream().anyMatch(year.group()::startsWith)) return "下沙";
        }
        return "仓前";
    }

    private Header findHeader(Workbook workbook,DataFormatter formatter) {
        Header best=null;List<Header> complete=new ArrayList<>();
        for(Sheet sheet:workbook) {
            Header candidate=null;
            for(int index=0;index<=Math.min(sheet.getLastRowNum(),29);index++) {
                Row row=sheet.getRow(index);if(row==null)continue;
                var columns=new EnumMap<Field,Integer>(Field.class);var duplicates=new LinkedHashSet<Field>();
                for(Cell cell:row) {
                    Field field=ALIASES.get(normalizeHeader(formatter.formatCellValue(cell)));
                    if(field!=null && columns.putIfAbsent(field,cell.getColumnIndex())!=null)duplicates.add(field);
                }
                if(columns.isEmpty())continue;
                var current=new Header(sheet,index,columns,duplicates);
                if(candidate==null || current.rank()>candidate.rank())candidate=current;
            }
            if(candidate!=null) {
                if(candidate.requiredCount()==REQUIRED_COUNT)complete.add(candidate);
                if(best==null || candidate.rank()>best.rank())best=candidate;
            }
        }
        if(complete.size()>1)throw new BusinessException(4002,"检测到多张教学任务工作表："+String.join("、",complete.stream().map(h->h.sheet.getSheetName()).toList())+"；请按工作表拆分文件后导入");
        if(best==null)throw new BusinessException(4002,"未找到教学任务表头，缺少必要字段："+String.join("、",Arrays.stream(Field.values()).filter(f->f.required).map(f->f.label).toList())+"；表头应位于工作表前30行");
        return best;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value,Normalizer.Form.NFKC).replace("\uFEFF","").replaceAll("(?U)\\s+","").trim();
    }
    private static String normalizeHeader(String value) { return normalize(value).replace("(必填)","").replace("*",""); }
    private String readText(Row row,int index,DataFormatter formatter,FormulaEvaluator evaluator,boolean numericHours) {
        Cell cell=row.getCell(index);if(cell==null)return "";
        try {
            if(cell.getCellType()==CellType.ERROR || (cell.getCellType()==CellType.FORMULA && evaluator.evaluate(cell).getCellType()==CellType.ERROR))throw error(row.getRowNum()+1,"第"+(index+1)+"列存在Excel公式错误");
            if(numericHours) {
                var value=cell.getCellType()==CellType.FORMULA?evaluator.evaluate(cell):null;
                if(cell.getCellType()==CellType.NUMERIC || value!=null && value.getCellType()==CellType.NUMERIC) {
                    if(DateUtil.isADateFormat(cell.getCellStyle().getDataFormat(),cell.getCellStyle().getDataFormatString()))throw error(row.getRowNum()+1,"总学时不能填写日期");
                    return java.math.BigDecimal.valueOf(value==null?cell.getNumericCellValue():value.getNumberValue()).stripTrailingZeros().toPlainString();
                }
            }
            return formatter.formatCellValue(cell,evaluator).trim();
        } catch(BusinessException e) {throw e;} catch(RuntimeException e) {throw error(row.getRowNum()+1,"无法读取第"+(index+1)+"列，请检查公式或单元格内容");}
    }
    private int parseHours(String text,int row,Field field) {
        var matcher=HOURS.matcher(normalize(text));
        if(matcher.matches())try {
            int hours=Integer.parseInt(matcher.group(1));if(hours>=(field == Field.HOURS || field == Field.TASK_HOURS ? 1 : 0) && hours<=100000)return hours;
        } catch(NumberFormatException ignored) { }
        throw error(row,field.label+"必须为"+(field == Field.HOURS || field == Field.TASK_HOURS ? "1" : "0")+"–100000的整数");
    }
    private int displayHours(String text,int taskHours) {
        if(!StringUtils.hasText(text))return taskHours;
        var matcher=HOURS.matcher(normalize(text));
        if(matcher.matches())try { int hours=Integer.parseInt(matcher.group(1));if(hours>0 && hours<=100000)return hours; }
        catch(NumberFormatException ignored) { }
        return taskHours;
    }
    private int parseWeekCount(String value,int row) {
        var odd=new ArrayList<int[]>();var even=new ArrayList<int[]>();
        for(String part:normalize(value).split("[,，;；、]",-1)) {
            var matcher=WEEK.matcher(part);
            if(!matcher.matches())throw error(row,"周次格式无效，请使用1-16周、1,3,5周等格式");
            try {
                int first=Integer.parseInt(matcher.group(1));int last=matcher.group(2)==null?first:Integer.parseInt(matcher.group(2));
                if(first<1 || last<first)throw error(row,"周次范围无效，起始周必须大于0且不晚于结束周");
                String parity=matcher.group(3);
                if(!"双".equals(parity)) addWeekRange(odd,(int)(((long)first+2)/2),(int)(((long)last+1)/2));
                if(!"单".equals(parity)) addWeekRange(even,(int)(((long)first+1)/2),last/2);
            } catch(NumberFormatException e) {throw error(row,"周次数值过大");}
        }
        long total=weekUnionSize(odd)+weekUnionSize(even);
        if(total<1 || total>Integer.MAX_VALUE)throw error(row,"周次数值无效");
        return (int)total;
    }
    private void addWeekRange(List<int[]> ranges,int first,int last) {
        if(first<=last) ranges.add(new int[]{first,last});
    }
    private long weekUnionSize(List<int[]> ranges) {
        ranges.sort(Comparator.comparingInt(r->r[0]));long total=0;int end=0;
        for(var range:ranges) {if(range[1]>end)total+=(long)range[1]-Math.max((long)range[0],(long)end+1)+1;end=Math.max(end,range[1]);}
        return total;
    }
    private String bounded(String value,int max,int row,String label) {
        if(value.length()>max)throw error(row,label+"最多"+max+"字");return value;
    }
    private String parseCampus(String value,int row) {
        String campus=normalize(value);if(campus.isEmpty())return null;
        if(campus.equals("下沙") || campus.equals("下沙校区"))return "下沙";
        if(campus.equals("仓前") || campus.equals("仓前校区"))return "仓前";
        throw error(row,"校区无效，仅支持下沙、仓前；未知校区请留空");
    }
    private BusinessException error(int row,String message) {return new BusinessException(4002,"第"+row+"行"+message);}
    private List<String> splitClassGroups(String raw) {
        return Arrays.stream(raw.split("[;；,，、/\\s]+" )).map(String::trim).filter(StringUtils::hasText).distinct().toList();
    }
    private String buildUniqueCourseCode(String courseCode,String teachingClassId,String teachingClass,int rowNo) {
        String base=StringUtils.hasText(teachingClassId)?teachingClassId.trim():StringUtils.hasText(courseCode) && StringUtils.hasText(teachingClass)?courseCode+"-"+teachingClass:StringUtils.hasText(courseCode)?courseCode:"ROW";
        String suffix="-R"+rowNo;
        return base.substring(0,Math.min(base.length(),50-suffix.length()))+suffix;
    }

    public static class ParsedCourseTaskRow {
        private int sourceRow;
        public int getSourceRow(){return sourceRow;}
        public void setSourceRow(int value){sourceRow=value;}
        private String taskTimeText;
        private String taskHourType;
        public String getTaskTimeText() { return taskTimeText; }
        public void setTaskTimeText(String value) { taskTimeText=value; }
        public String getTaskHourType() { return taskHourType; }
        public void setTaskHourType(String value) { taskHourType=value; }
        private String campus;
        public String getCampus() { return campus; }
        public void setCampus(String campus) { this.campus = campus; }
        private String subjectCode;
        private String teachingClass;
        public String getSubjectCode() { return subjectCode; }
        public void setSubjectCode(String value) { subjectCode = value; }
        public String getTeachingClass() { return teachingClass; }
        public void setTeachingClass(String value) { teachingClass = value; }
        private String courseCode;
        private String courseName;
        private String teacherName;
        private List<String> classGroups;
        private Integer totalHours;
        private String weeksText;
        private Integer lessonCount;

        public String getCourseCode() {
            return courseCode;
        }

        public void setCourseCode(String courseCode) {
            this.courseCode = courseCode;
        }

        public String getCourseName() {
            return courseName;
        }

        public void setCourseName(String courseName) {
            this.courseName = courseName;
        }

        public String getTeacherName() {
            return teacherName;
        }

        public void setTeacherName(String teacherName) {
            this.teacherName = teacherName;
        }

        public List<String> getClassGroups() {
            return classGroups;
        }

        public void setClassGroups(List<String> classGroups) {
            this.classGroups = classGroups;
        }

        public Integer getTotalHours() {
            return totalHours;
        }

        public void setTotalHours(Integer totalHours) {
            this.totalHours = totalHours;
        }

        public String getWeeksText() {
            return weeksText;
        }

        public void setWeeksText(String weeksText) {
            this.weeksText = weeksText;
        }

        public Integer getLessonCount() {
            return lessonCount;
        }

        public void setLessonCount(Integer lessonCount) {
            this.lessonCount = lessonCount;
        }
    }
}
