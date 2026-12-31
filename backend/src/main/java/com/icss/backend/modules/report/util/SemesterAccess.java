package com.icss.backend.modules.report.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;

public final class SemesterAccess {
    private SemesterAccess() {}
    public static Semester readable(Semester semester) {
        if (semester == null || semester.getDeletedAt() != null)
            throw new BusinessException(4004, "学期不存在或已删除");
        return semester;
    }
    public static Semester writable(Semester semester) {
        readable(semester);
        if (!Integer.valueOf(1).equals(semester.getNeedsSchedule()))
            throw new BusinessException(4002, "该学期已转为历史学期，请重新选择当前待排学期");
        return semester;
    }
}
