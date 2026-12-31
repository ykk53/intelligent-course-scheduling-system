package com.icss.backend.modules.schedule.dto;

import java.time.LocalDateTime;

public record ScheduleChangeLogVO(
        Long id,
        String actionType,
        String summary,
        String actorName,
        String status,
        boolean undoable,
        LocalDateTime createdAt,
        LocalDateTime undoneAt
) {
}
