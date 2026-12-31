package com.icss.backend.modules.course;

import org.apache.poi.ss.usermodel.Row;
import java.util.Map;

/** Named headers for the previous teaching-office export layout. */
public final class CourseImportTestSupport {
    private CourseImportTestSupport() { }
    public static void header(Row row) {
        Map.of(4,"教师姓名",7,"课程代码",8,"课程名称",9,"教学班",10,"教学班组成",12,"总学时",15,"教学班编号",16,"周次")
                .forEach((index,name)->row.createCell(index).setCellValue(name));
    }
}
