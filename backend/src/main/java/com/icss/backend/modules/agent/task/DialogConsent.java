package com.icss.backend.modules.agent.task;

import java.util.regex.Pattern;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

/** Domain verbs are matched against the actual server-held preview, never a model-selected permission. */
final class DialogConsent {
    private DialogConsent(){}
    private static final Pattern PREFIX=Pattern.compile("^(?:是的?|对|好的?|嗯|行|可以|确认|确定|同意|请|麻烦你|帮我|直接|现在|就|按这个方案|按这个|按上面|按这样|照这个|这样|照这样|按你说的|把它|按预览|按这版)*+");
    private static final String SAVE="保存|写入|提交|保存修改|保存变更|保存到系统里|保存到系统";
    static void require(String answer,Operation.Action action) {
        if(answer==null||answer.length()>120)throw invalid("请先核对本次变更");
        String word=PREFIX.matcher(answer.replaceAll("[，,。！!\\s]","")).replaceFirst("").replaceFirst("(?:一下|吧|了|就行|下来|进去)$","");
        String verbs=action==null?"发布|保存并发布|应用并发布|发布课表|发布这版课表":switch(action) {
            case TEACHER_DELETE,COURSE_DELETE,USER_DELETE,DRAFT_DELETE,PUBLIC_DELETE,SEMESTER_DELETE -> "删除|删掉|移除";
            case IMPORT -> "覆盖导入|替换并导入|导入教学任务|覆盖教学任务|覆盖现有教学任务";
            case PUBLIC_IMPORT -> "导入|覆盖导入|导入公共课表?";
            case HISTORY_IMPORT -> "导入|覆盖导入|导入历史课表";
            case USER_ROLE -> "变更角色|修改角色|调整角色";
            case USER_UPDATE -> "修改账号|更新账号";
            case RULES -> "保存规则|更新规则|修改规则|保存排课规则";
            case SEMESTER_CURRENT -> "切换学期|切换当前学期";
            case TEACHER_CREATE -> "登记|添加|创建|添加教师|新增教师|"+SAVE;
            case COURSE_CREATE -> "添加|创建|添加课程|新增课程|"+SAVE;
            case SEMESTER_CREATE -> "添加|创建|添加学期|新增学期|"+SAVE;
            case USER_CREATE -> "创建|创建账号|新增账号|"+SAVE;
            case TEACHER_UPDATE -> "修改|更新|修改教师|"+SAVE;
            case COURSE_UPDATE -> "修改|更新|修改课程|"+SAVE;
            case POSITION_SAVE -> "安排|移动|调整|调课|"+SAVE;
            case DRAFT_SAVE -> "保存草稿|"+SAVE;
            case POSITION_DELETE -> "移回待排池|移回待排";
            default -> SAVE;
        };
        if(!word.matches(verbs))throw invalid("还没有写入。请核对预览，明确说明希望执行的操作。");
    }
}