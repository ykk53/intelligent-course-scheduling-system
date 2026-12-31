package com.icss.backend.modules.course.dto;

import java.util.List;

public record CourseImportFieldVO(String key, String label, boolean required,
        List<String> aliases, String description) { }
