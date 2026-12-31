package com.icss.backend.modules.course.util;

import com.icss.backend.common.exception.BusinessException;
import java.util.*;
import java.util.regex.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.springframework.stereotype.Component;

/** Strict reader for the class-column/day-row timetable. Never guesses missing coordinates. */
@Component
public class PublicCourseExcelParser {
    private static final Pattern PERIOD = Pattern.compile("(\\d{1,2})\\s*[-–—~至到]\\s*(\\d{1,2})");
    private static final Pattern ENTRY = Pattern.compile("(.+?)\\s+地点\\s*[:：]\\s*(.*?)\\s+周数\\s*[:：]\\s*(.*?)\\s*[（(](\\d{1,2})\\s*[-–—~至到]\\s*(\\d{1,2})节[)）]\\s+教师\\s*[:：]\\s*(.+)");
    private static final Pattern NAME = Pattern.compile("^(.+?)\\s+地点\\s*[:：]");
    private static final Pattern WEEKS = Pattern.compile("(\\d{1,2})(?:-(\\d{1,2}))?");
    private static final List<String> DAYS = List.of("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日");

    public record Entry(String name, String teacher, String weeks, List<Integer> weekNumbers,
                        String location, String className, int day, int start, int span) { }

    public List<Entry> parse(Workbook workbook) {
        return parseWorkbook(workbook).entries();
    }
    public record FilteredEntry(String courseName, String sheetName, String cell) { }
    public record ParsedWorkbook(List<Entry> entries, List<String> classNames, List<FilteredEntry> filteredEntries) { }
    public ParsedWorkbook parseWorkbook(Workbook workbook) {
        return parseWorkbook(workbook, false);
    }
    public ParsedWorkbook parseWorkbook(Workbook workbook, boolean excludeInternationalStudents) {
        return parseWorkbook(workbook, excludeInternationalStudents, Set.of());
    }
    public ParsedWorkbook parseWorkbook(Workbook workbook, boolean excludeInternationalStudents, Collection<String> taskCourseNames) {
        var result = new LinkedHashSet<Entry>();
        var allClasses = new LinkedHashSet<String>();
        var filtered = new ArrayList<FilteredEntry>();
        var taskNames = taskCourseNames.stream().map(PublicCourseExcelParser::normalizeCourseName)
                .filter(name -> !name.isBlank()).collect(java.util.stream.Collectors.toSet());
        boolean excludedAny = false;
        DataFormatter formatter = new DataFormatter(Locale.CHINA);
        for (Sheet sheet : workbook) {
            if (sheet.getLastRowNum() > 2000) fail(sheet, 0, 0, "表格行数超过2000");
            int header = -1;
            for (int r = 0; r <= Math.min(20, sheet.getLastRowNum()); r++) {
                if (text(sheet, r, 1, formatter).equals("节次")) { header = r; break; }
            }
            if (header < 0) fail(sheet, 0, 0, "未找到第二列“节次”表头");
            int columns = sheet.getRow(header).getLastCellNum();
            if (columns < 3 || columns > 300) fail(sheet, header, 1, "班级列数量无效");
            Map<Integer, String> classes = new LinkedHashMap<>();
            Set<Integer> excludedColumns = new HashSet<>();
            Set<String> unique = new HashSet<>();
            for (int c = 2; c < columns; c++) {
                String name = text(sheet, header, c, formatter).replaceFirst("课表$", "").trim();
                String normalized = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC)
                        .replace("\uFEFF", "").replaceAll("(?U)\\s+", "");
                if (excludeInternationalStudents && normalized.contains("留学生")) {
                    excludedColumns.add(c);
                    excludedAny = true;
                    continue;
                }
                if (name.isBlank() || name.length() > 100 || name.matches(".*[;,，；\\r\\n].*")) fail(sheet, header, c, "班级名称为空或无效");
                if (!unique.add(name)) fail(sheet, header, c, "班级名称重复");
                classes.put(c, name);
                allClasses.add(name);
            }
            int day = 0;
            Map<String, Set<Integer>> coverage = new HashMap<>();
            Map<String, Set<Integer>> expected = new HashMap<>();
            Set<String> rowCoordinates = new HashSet<>();
            for (int r = header + 1; r <= sheet.getLastRowNum(); r++) {
                String dayText = text(sheet, r, 0, formatter);
                String rowPeriod = text(sheet, r, 1, formatter);
                boolean hasContent = false;
                Row row = sheet.getRow(r);
                int last = row == null ? 0 : row.getLastCellNum();
                for (int c = 2; c < last; c++) if (!excludedColumns.contains(c) && !text(sheet, r, c, formatter).isBlank()) hasContent = true;
                if (!dayText.isBlank()) {
                    int index = DAYS.indexOf(dayText.replace("周", "星期").replace("天", "日"));
                    if (index < 0) { if (!hasContent && rowPeriod.isBlank()) continue; fail(sheet, r, 0, "星期标识无效"); }
                    day = index + 1;
                }
                if (rowPeriod.isBlank() && !hasContent) continue;
                Matcher period = PERIOD.matcher(rowPeriod);
                if (day == 0 || !period.matches()) fail(sheet, r, 1, "星期或行节次缺失/无效");
                int rowStart = Integer.parseInt(period.group(1)), rowEnd = Integer.parseInt(period.group(2));
                if (rowStart < 1 || rowEnd < rowStart || rowEnd > 18) fail(sheet, r, 1, "行节次范围无效");
                for (int u = rowStart; u <= rowEnd; u++) if (!rowCoordinates.add(day + ":" + u)) fail(sheet, r, 1, "同一天节次行重复");
                for (int c = 2; c < last; c++) {
                    if (excludedColumns.contains(c)) continue;
                    String raw = text(sheet, r, c, formatter);
                    if (raw.isBlank()) continue;
                    if (!classes.containsKey(c)) fail(sheet, r, c, "课程所在列缺少班级表头");
                    for (String line : raw.split("\\R+")) {
                        // Identify only the name before public-course-specific time/teacher validation.
                        Matcher nameMatch = NAME.matcher(line.trim());
                        String candidate = nameMatch.find() ? nameMatch.group(1) : line.trim();
                        if (taskNames.contains(normalizeCourseName(candidate))) {
                            filtered.add(new FilteredEntry(normalizeCourseName(candidate), sheet.getSheetName(),
                                    CellReference.convertNumToColString(c) + (r + 1)));
                            continue;
                        }
                        if (day > 5) fail(sheet, r, c, "当前工作台仅支持周一至周五，请移除周末课程后重试");
                        // Retained course cells cannot be merged: their coordinates would be ambiguous.
                        for (var merged : sheet.getMergedRegions()) if (merged.isInRange(r, c)) fail(sheet, r, c, "课程单元格不能合并");
                        Matcher m = ENTRY.matcher(line.trim());
                        if (!m.matches()) fail(sheet, r, c, "课程格式无效，需包含课程名、地点、周数(起止节次)、教师");
                        String name = m.group(1).replaceFirst("[★☆○〇●◯◎]+$", "").trim();
                        String teacher = m.group(6).trim(), location = m.group(2).trim();
                        String weeks = m.group(3).replace('，', ',').replace('、', ',').replaceAll("\\s", "").replace("周", "") + "周";
                        List<Integer> weekNumbers = parseWeeks(weeks, sheet, r, c);
                        int start = Integer.parseInt(m.group(4)), end = Integer.parseInt(m.group(5));
                        if (name.isBlank() || name.length() > 200 || teacher.isBlank() || teacher.length() > 100 || location.length() > 100 || weeks.length() > 100) fail(sheet, r, c, "课程名/教师/地点/周数为空或超长");
                        if (start < 1 || end < start || end > 18 || start > rowEnd || end < rowStart) fail(sheet, r, c, "文字节次与所在行不相交或范围无效");
                        Entry entry = new Entry(name, teacher, weeks, weekNumbers, location, classes.get(c), day, start, end - start + 1);
                        result.add(entry);
                        String key = entry.toString();
                        expected.put(key, new HashSet<>());
                        for (int u = start; u <= end; u++) expected.get(key).add(u);
                        Set<Integer> seen = coverage.computeIfAbsent(key, ignored -> new HashSet<>());
                        for (int u = Math.max(start, rowStart); u <= Math.min(end, rowEnd); u++) seen.add(u);
                    }
                }
            }
            for (String key : expected.keySet()) if (!coverage.get(key).equals(expected.get(key))) fail(sheet, header, 1, "跨行课程不完整，文字节次未在对应行完整出现：" + key);
        }
        if (result.isEmpty() && !filtered.isEmpty()) throw new BusinessException(4002,
                "按任务表课程名过滤专业课后没有可导入的公共课，未修改原课表");
        if (result.isEmpty()) throw new BusinessException(4002, excludedAny
                ? "排除留学生班级后没有可导入的公共课，未修改原课表；如需导入，请关闭“排除留学生课程”后重试"
                : "公共课表没有可导入的课程");
        return new ParsedWorkbook(List.copyOf(result), List.copyOf(allClasses), List.copyOf(filtered));
    }

    public static String normalizeCourseName(String name) {
        return java.text.Normalizer.normalize(Objects.toString(name, ""), java.text.Normalizer.Form.NFKC)
                .replace("\uFEFF", "").replaceAll("(?U)\\s+", "").replaceFirst("[★☆○〇●◯◎]+$", "");
    }

    private List<Integer> parseWeeks(String text, Sheet sheet, int row, int col) {
        String value = text.replaceFirst("周$", "");
        var weeks = new TreeSet<Integer>();
        for (String token : value.split(",", -1)) {
            Matcher m = WEEKS.matcher(token);
            if (!m.matches()) fail(sheet, row, col, "周数无效，支持1-16周或1,3,5周等明确周次");
            int first = Integer.parseInt(m.group(1)), last = m.group(2) == null ? first : Integer.parseInt(m.group(2));
            if (first < 1 || last < first || last > 30) fail(sheet, row, col, "周次范围必须为1–30");
            for (int week = first; week <= last; week++) if (!weeks.add(week)) fail(sheet, row, col, "周次重复");
        }
        return List.copyOf(weeks);
    }

    private String text(Sheet sheet, int r, int c, DataFormatter formatter) {
        Row row = sheet.getRow(r); Cell cell = row == null ? null : row.getCell(c);
        if (cell != null && (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR)) fail(sheet, r, c, "不支持公式或错误单元格");
        return formatter.formatCellValue(cell).trim();
    }
    private void fail(Sheet sheet, int row, int col, String message) {
        throw new BusinessException(4002, sheet.getSheetName() + "!" + CellReference.convertNumToColString(col) + (row + 1) + "：" + message);
    }
}
