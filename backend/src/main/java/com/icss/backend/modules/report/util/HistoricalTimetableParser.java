package com.icss.backend.modules.report.util;

import com.icss.backend.common.exception.BusinessException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class HistoricalTimetableParser {

    private static final Pattern RANGE_PATTERN = Pattern.compile("(\\d{1,2})\\s*[-~到]\\s*(\\d{1,2})");
    private static final Pattern SINGLE_PERIOD_PATTERN = Pattern.compile("第?\\s*(\\d{1,2})\\s*节");
    private static final Pattern WEEK_PATTERN = Pattern.compile("(\\d{1,2}(?:\\s*[-~]\\s*\\d{1,2})?(?:\\s*,\\s*\\d{1,2}(?:\\s*[-~]\\s*\\d{1,2})?)*)\\s*(?:周|周次)?(?:单周|双周|\\(单\\)|\\(双\\))?");
    private static final Pattern TEACHER_PATTERN = Pattern.compile("([\\p{IsHan}A-Za-z]{2,20})(?:老师|教师)");
    private static final Pattern TEACHER_FIELD_PATTERN = Pattern.compile("教师\\s*[:：]\\s*([\\p{IsHan}A-Za-z,，]{2,40})");
    private static final Pattern LOCATION_FIELD_PATTERN = Pattern.compile("地点\\s*[:：]\\s*([^\\n]+)");

    private final DataFormatter formatter = new DataFormatter(Locale.CHINA);

    public ParsedWorkbook parse(Workbook workbook) {
        List<ParsedEntry> entries = new ArrayList<>();
        int sheetCount = workbook.getNumberOfSheets();

        for (int i = 0; i < sheetCount; i++) {
            Sheet sheet = workbook.getSheetAt(i);
            if (sheet == null) {
                continue;
            }
            entries.addAll(parseSheetByColumnHeaderLayout(sheet));
            if (entries.isEmpty()) {
                entries.addAll(parseSheetByGridLayout(sheet));
            }
        }

        if (entries.isEmpty()) {
            throw new BusinessException(4002, "cannot parse any timetable entry from workbook");
        }

        return new ParsedWorkbook(entries, sheetCount);
    }

    private List<ParsedEntry> parseSheetByGridLayout(Sheet sheet) {
        String classGroup = cleanText(sheet.getSheetName());
        if (!StringUtils.hasText(classGroup)) {
            classGroup = "UNKNOWN_CLASS";
        }

        Map<Integer, Integer> dayColumnMap = detectDayColumns(sheet);
        Map<Integer, PeriodInfo> periodRowMap = detectPeriodRows(sheet);
        List<ParsedEntry> result = new ArrayList<>();
        Set<String> dedup = new HashSet<>();

        if (dayColumnMap.isEmpty() || periodRowMap.isEmpty()) {
            return result;
        }

        for (Map.Entry<Integer, PeriodInfo> rowEntry : periodRowMap.entrySet()) {
            int rowIndex = rowEntry.getKey();
            PeriodInfo rowPeriod = rowEntry.getValue();

            for (Map.Entry<Integer, Integer> dayColEntry : dayColumnMap.entrySet()) {
                int colIndex = dayColEntry.getKey();
                int dayOfWeek = dayColEntry.getValue();

                CellAnchor anchor = resolveAnchor(sheet, rowIndex, colIndex);
                if (anchor.rowIndex() != rowIndex) {
                    continue;
                }

                String rawText = getCellText(sheet, anchor.rowIndex(), anchor.colIndex());
                if (!StringUtils.hasText(rawText)) {
                    continue;
                }

                PeriodInfo finalPeriod = rowPeriod;
                if (anchor.range() != null) {
                    PeriodInfo endRowPeriod = periodRowMap.get(anchor.range().getLastRow());
                    if (endRowPeriod != null && endRowPeriod.endUnit() >= rowPeriod.startUnit()) {
                        finalPeriod = new PeriodInfo(rowPeriod.startUnit(), endRowPeriod.endUnit());
                    }
                }

                CourseCellInfo info = parseCellInfo(rawText);
                if (!StringUtils.hasText(info.courseName())) {
                    continue;
                }

                int spanUnits = Math.max(1, finalPeriod.endUnit() - finalPeriod.startUnit() + 1);
                String dedupKey = classGroup + "|" + dayOfWeek + "|" + finalPeriod.startUnit() + "|" + info.courseName() + "|" + info.teacherName() + "|" + info.weeksText() + "|" + info.location();
                if (!dedup.add(dedupKey)) {
                    continue;
                }

                result.add(new ParsedEntry(
                        classGroup,
                        truncate(info.courseName(), 200),
                        truncate(info.teacherName(), 100),
                        truncate(info.weeksText(), 100),
                        dayOfWeek,
                        finalPeriod.startUnit(),
                        spanUnits,
                        truncate(info.location(), 100),
                        truncate(rawText.replace("\r", "").trim(), 500)
                ));
            }
        }

        return result;
    }

    private List<ParsedEntry> parseSheetByColumnHeaderLayout(Sheet sheet) {
        List<ParsedEntry> result = new ArrayList<>();
        int headerRowIndex = detectColumnHeaderRow(sheet);
        if (headerRowIndex < 0) {
            return result;
        }

        Map<Integer, ColumnPeriodInfo> columnPeriodMap = detectColumnPeriods(sheet, headerRowIndex);
        if (columnPeriodMap.isEmpty()) {
            return result;
        }

        Set<String> dedup = new HashSet<>();
        int lastRow = sheet.getLastRowNum();
        for (int r = headerRowIndex + 1; r <= lastRow; r++) {
            String classGroup = cleanText(getCellText(sheet, r, 0));
            if (!StringUtils.hasText(classGroup)) {
                continue;
            }
            classGroup = classGroup.replace("课表", "").trim();
            for (Map.Entry<Integer, ColumnPeriodInfo> colEntry : columnPeriodMap.entrySet()) {
                int c = colEntry.getKey();
                ColumnPeriodInfo period = colEntry.getValue();
                String rawText = getCellText(sheet, r, c);
                if (!StringUtils.hasText(rawText)) {
                    continue;
                }

                for (CourseCellInfo info : parseCellInfos(rawText)) {
                    if (!StringUtils.hasText(info.courseName())) {
                        continue;
                    }
                    int spanUnits = Math.max(1, period.endUnit() - period.startUnit() + 1);
                    String dedupKey = classGroup + "|" + period.dayOfWeek() + "|" + period.startUnit()
                            + "|" + info.courseName() + "|" + info.teacherName() + "|" + info.weeksText() + "|" + info.location();
                    if (!dedup.add(dedupKey)) {
                        continue;
                    }
                    result.add(new ParsedEntry(
                            classGroup,
                            truncate(info.courseName(), 200),
                            truncate(info.teacherName(), 100),
                            truncate(info.weeksText(), 100),
                            period.dayOfWeek(),
                            period.startUnit(),
                            spanUnits,
                            truncate(info.location(), 100),
                            truncate(rawText.replace("\r", "").trim(), 500)
                    ));
                }
            }
        }
        return result;
    }

    private Map<Integer, Integer> detectDayColumns(Sheet sheet) {
        Map<Integer, Integer> dayColumnMap = new LinkedHashMap<>();
        int lastRow = Math.min(sheet.getLastRowNum(), 20);

        for (int r = 0; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            int lastCell = Math.max(row.getLastCellNum(), (short) 0);
            for (int c = 0; c < lastCell; c++) {
                String text = normalizeForMatch(getCellText(sheet, r, c));
                Integer day = parseDayOfWeek(text);
                if (day != null) {
                    dayColumnMap.putIfAbsent(c, day);
                }
            }
        }

        return dayColumnMap;
    }

    private Map<Integer, PeriodInfo> detectPeriodRows(Sheet sheet) {
        Map<Integer, PeriodInfo> map = new HashMap<>();
        int lastRow = sheet.getLastRowNum();

        for (int r = 0; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }

            StringBuilder sb = new StringBuilder();
            for (int c = 0; c <= 3; c++) {
                String cellText = cleanText(getCellText(sheet, r, c));
                if (StringUtils.hasText(cellText)) {
                    if (!sb.isEmpty()) {
                        sb.append(' ');
                    }
                    sb.append(cellText);
                }
            }

            PeriodInfo period = parsePeriodInfo(sb.toString());
            if (period != null) {
                map.put(r, period);
            }
        }

        return map;
    }

    private PeriodInfo parsePeriodInfo(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }

        Matcher rangeMatcher = RANGE_PATTERN.matcher(text);
        if (rangeMatcher.find()) {
            int start = Integer.parseInt(rangeMatcher.group(1));
            int end = Integer.parseInt(rangeMatcher.group(2));
            if (start <= end && start >= 1 && end <= 30) {
                return new PeriodInfo(start, end);
            }
        }

        Matcher singleMatcher = SINGLE_PERIOD_PATTERN.matcher(text);
        if (singleMatcher.find()) {
            int unit = Integer.parseInt(singleMatcher.group(1));
            if (unit >= 1 && unit <= 30) {
                return new PeriodInfo(unit, unit);
            }
        }

        return null;
    }

    private CourseCellInfo parseCellInfo(String rawText) {
        String normalized = rawText.replace("\r", "\n").replace("\t", " ");
        String[] lines = normalized.split("\\n+");

        List<String> cleanLines = new ArrayList<>();
        for (String line : lines) {
            String clean = cleanText(line);
            if (StringUtils.hasText(clean)) {
                cleanLines.add(clean);
            }
        }

        String courseName = cleanLines.isEmpty() ? cleanText(rawText) : cleanLines.get(0);
        String teacherName = null;
        String weeksText = null;
        String location = null;

        Matcher teacherMatcher = TEACHER_PATTERN.matcher(normalized);
        if (teacherMatcher.find()) {
            teacherName = teacherMatcher.group(1);
        }
        Matcher teacherFieldMatcher = TEACHER_FIELD_PATTERN.matcher(normalized);
        if (teacherFieldMatcher.find()) {
            teacherName = teacherFieldMatcher.group(1).replace("，", ",").trim();
        }

        Matcher weekMatcher = WEEK_PATTERN.matcher(normalized);
        if (weekMatcher.find()) {
            weeksText = cleanText(weekMatcher.group(0));
        }
        Matcher locationFieldMatcher = LOCATION_FIELD_PATTERN.matcher(normalized);
        if (locationFieldMatcher.find()) {
            location = cleanText(locationFieldMatcher.group(1));
        }

        for (String line : cleanLines) {
            if (!StringUtils.hasText(teacherName) && looksLikeTeacher(line)) {
                teacherName = line.replace("老师", "").replace("教师", "").trim();
            }
            if (!StringUtils.hasText(location) && looksLikeLocation(line)) {
                location = line;
            }
        }

        if (!StringUtils.hasText(location)) {
            String[] tokens = normalized.split("[/|｜]");
            for (String token : tokens) {
                String candidate = cleanText(token);
                if (looksLikeLocation(candidate)) {
                    location = candidate;
                    break;
                }
            }
        }

        return new CourseCellInfo(
                cleanText(courseName),
                cleanText(teacherName),
                cleanText(weeksText),
                cleanText(location)
        );
    }

    private List<CourseCellInfo> parseCellInfos(String rawText) {
        List<CourseCellInfo> result = new ArrayList<>();
        String normalized = rawText.replace("\r", "\n");
        String[] blocks = normalized.split("\\n(?=[^\\n]*[★○●])");
        for (String block : blocks) {
            String b = cleanText(block);
            if (!StringUtils.hasText(b)) {
                continue;
            }
            result.add(parseCellInfo(b));
        }
        if (result.isEmpty()) {
            result.add(parseCellInfo(rawText));
        }
        return result;
    }

    private int detectColumnHeaderRow(Sheet sheet) {
        int maxRow = Math.min(sheet.getLastRowNum(), 10);
        for (int r = 0; r <= maxRow; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            int hit = 0;
            int lastCell = Math.max(row.getLastCellNum(), (short) 0);
            for (int c = 0; c < lastCell; c++) {
                String text = cleanText(getCellText(sheet, r, c));
                if (isDayPeriodHeader(text)) {
                    hit++;
                }
            }
            if (hit >= 5) {
                return r;
            }
        }
        return -1;
    }

    private Map<Integer, ColumnPeriodInfo> detectColumnPeriods(Sheet sheet, int headerRowIndex) {
        Map<Integer, ColumnPeriodInfo> map = new LinkedHashMap<>();
        Row row = sheet.getRow(headerRowIndex);
        if (row == null) {
            return map;
        }
        int lastCell = Math.max(row.getLastCellNum(), (short) 0);
        for (int c = 1; c < lastCell; c++) {
            String text = cleanText(getCellText(sheet, headerRowIndex, c));
            ColumnPeriodInfo info = parseColumnPeriod(text);
            if (info != null) {
                map.put(c, info);
            }
        }
        return map;
    }

    private boolean isDayPeriodHeader(String text) {
        return parseColumnPeriod(text) != null;
    }

    private ColumnPeriodInfo parseColumnPeriod(String text) {
        if (!StringUtils.hasText(text) || !text.contains("/")) {
            return null;
        }
        String[] parts = text.split("/");
        if (parts.length < 2) {
            return null;
        }
        Integer day = parseDayOfWeek(normalizeForMatch(parts[0]));
        if (day == null) {
            return null;
        }
        PeriodInfo period = parsePeriodInfo(parts[1]);
        if (period == null) {
            return null;
        }
        return new ColumnPeriodInfo(day, period.startUnit(), period.endUnit());
    }

    private CellAnchor resolveAnchor(Sheet sheet, int rowIndex, int colIndex) {
        for (CellRangeAddress range : sheet.getMergedRegions()) {
            if (range.isInRange(rowIndex, colIndex)) {
                return new CellAnchor(range.getFirstRow(), range.getFirstColumn(), range);
            }
        }
        return new CellAnchor(rowIndex, colIndex, null);
    }

    private String getCellText(Sheet sheet, int rowIndex, int colIndex) {
        Row row = sheet.getRow(rowIndex);
        if (row == null) {
            return "";
        }
        Cell cell = row.getCell(colIndex);
        if (cell == null) {
            return "";
        }
        return formatter.formatCellValue(cell);
    }

    private Integer parseDayOfWeek(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        if (text.contains("周一") || text.contains("星期一") || text.contains("mon")) {
            return 1;
        }
        if (text.equals("一")) {
            return 1;
        }
        if (text.contains("周二") || text.contains("星期二") || text.contains("tue")) {
            return 2;
        }
        if (text.equals("二")) {
            return 2;
        }
        if (text.contains("周三") || text.contains("星期三") || text.contains("wed")) {
            return 3;
        }
        if (text.equals("三")) {
            return 3;
        }
        if (text.contains("周四") || text.contains("星期四") || text.contains("thu")) {
            return 4;
        }
        if (text.equals("四")) {
            return 4;
        }
        if (text.contains("周五") || text.contains("星期五") || text.contains("fri")) {
            return 5;
        }
        if (text.equals("五")) {
            return 5;
        }
        if (text.contains("周六") || text.contains("星期六") || text.contains("sat")) {
            return 6;
        }
        if (text.equals("六")) {
            return 6;
        }
        if (text.contains("周日") || text.contains("周天") || text.contains("星期日") || text.contains("星期天") || text.contains("sun")) {
            return 7;
        }
        if (text.equals("日") || text.equals("天") || text.equals("七")) {
            return 7;
        }
        return null;
    }

    private boolean looksLikeTeacher(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String clean = cleanText(text);
        if (clean.length() > 20) {
            return false;
        }
        return clean.contains("老师") || clean.contains("教师");
    }

    private boolean looksLikeLocation(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String clean = cleanText(text);
        return clean.contains("楼")
                || clean.contains("教")
                || clean.contains("室")
                || clean.contains("实验")
                || clean.contains("机房")
                || clean.contains("馆")
                || clean.matches(".*[A-Z]-?\\d{2,4}.*")
                || clean.matches(".*[A-Z]\\d{2,4}.*");
    }

    private String normalizeForMatch(String text) {
        return cleanText(text).toLowerCase(Locale.ROOT).replace(" ", "");
    }

    private String cleanText(String text) {
        if (text == null) {
            return null;
        }
        return text.replace('\u00A0', ' ').trim();
    }

    private String truncate(String text, int maxLength) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String clean = text.trim();
        if (clean.length() <= maxLength) {
            return clean;
        }
        return clean.substring(0, maxLength);
    }

    public record ParsedWorkbook(List<ParsedEntry> entries, int sheetCount) {
    }

    public record ParsedEntry(
            String classGroup,
            String courseName,
            String teacherName,
            String weeksText,
            Integer dayOfWeek,
            Integer startUnit,
            Integer spanUnits,
            String location,
            String rawText
    ) {
    }

    private record PeriodInfo(int startUnit, int endUnit) {
    }

    private record CourseCellInfo(String courseName, String teacherName, String weeksText, String location) {
    }

    private record CellAnchor(int rowIndex, int colIndex, CellRangeAddress range) {
    }

    private record ColumnPeriodInfo(int dayOfWeek, int startUnit, int endUnit) {
    }
}
