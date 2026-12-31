package com.icss.backend.modules.schedule.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WeeksTextParser {

    private static final Pattern RANGE_PATTERN = Pattern.compile("(\\d+)\\s*[-~]\\s*(\\d+)");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\d+");

    public int parseWeekCount(String weeksText) {
        if (weeksText == null || weeksText.isBlank()) {
            return 16;
        }
        String normalized = weeksText.replace("\\u5468", "").replace(" ", "").trim();
        if (normalized.isEmpty()) {
            return 16;
        }

        String[] parts = normalized.split("[,\\uFF0C\\u3001]");
        int total = 0;
        for (String part : parts) {
            if (part.isBlank()) {
                continue;
            }
            Matcher rangeMatcher = RANGE_PATTERN.matcher(part);
            if (rangeMatcher.find()) {
                int start = Integer.parseInt(rangeMatcher.group(1));
                int end = Integer.parseInt(rangeMatcher.group(2));
                if (end >= start) {
                    total += (end - start + 1);
                }
                continue;
            }
            Matcher singleMatcher = NUMBER_PATTERN.matcher(part);
            if (singleMatcher.find()) {
                total += 1;
            }
        }
        return total > 0 ? total : 16;
    }
}
