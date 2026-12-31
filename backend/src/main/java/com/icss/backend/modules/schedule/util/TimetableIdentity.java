package com.icss.backend.modules.schedule.util;

import java.text.Normalizer;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Matching keys only: original names, course variants and persisted display values remain intact. */
public final class TimetableIdentity {
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern DECORATIONS = Pattern.compile("^[★●○]+|[★●○]+$");
    private static final int CACHE_LIMIT = 4096;
    private static final ConcurrentHashMap<String,String> COURSE_KEYS = new ConcurrentHashMap<>();
    private TimetableIdentity() { }

    public static String textKey(String value) {
        return SPACES.matcher(Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKC))
                .replaceAll("").toLowerCase(Locale.ROOT);
    }

    public static String courseKey(String value) {
        // These are the course-type decorations emitted by the historical timetable format.
        // Do not remove A/B, numerals, parentheses or words such as 实验/实训.
        if(value==null)return "";
        String cached=COURSE_KEYS.get(value);
        if(cached!=null)return cached;
        String key=DECORATIONS.matcher(textKey(value)).replaceAll("");
        // Raw immutable strings are the keys: changing a course name cannot reuse a stale value.
        if(COURSE_KEYS.size()>=CACHE_LIMIT)COURSE_KEYS.clear();
        COURSE_KEYS.putIfAbsent(value,key);
        return key;
    }
}
