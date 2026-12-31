package com.icss.backend.modules.agent.task;

import jakarta.validation.constraints.*;
import java.util.*;
import java.util.function.Function;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

public final class Operation {
    private Operation() {}
    public enum Action {
        COURSE_CREATE("新增课程","name teacher classGroup duration weeks lessonCount courseCode location"),
        COURSE_UPDATE("修改课程","id name teacher classGroup duration weeks lessonCount location"),
        COURSE_DELETE("删除课程","id"),
        TEACHER_CREATE("新增教师","name number title"),
        TEACHER_UPDATE("修改教师","id name number title"),
        TEACHER_DELETE("删除教师","id"),
        PREFERENCE("教师时段偏好","id day period preference"),
        PARTICIPATION("修改参排范围","id excluded"),
        BINDING("理论实验设置","id theoryUnits labUnits separate differentDay"),
        SEMESTER_CREATE("新增学期","year term"),
        SEMESTER_CURRENT("切换当前学期","id"),
        SEMESTER_VISIBILITY("学期显示范围","id hidden"),
        SEMESTER_DELETE("删除学期","id"),
        RULES("全局排课规则","morning afternoon evening overlap cross minutes"),
        USER_CREATE("新增普通账号","username displayName"),
        USER_UPDATE("修改账号","id displayName enabled"),
        USER_ROLE("变更账号角色","id role"),
        USER_DELETE("删除账号","id"),
        POSITION_SAVE("安排或移动课程","id day period"),
        POSITION_DELETE("移回待排池","id"),
        DRAFT_SAVE("保存课表为草稿","slot name"),
        DRAFT_DELETE("删除课表草稿","slot"),
        IMPORT_LOCK("导入课程位置锁定","id locked"),
        PUBLIC_IMPORT("导入公共课表","excludeInternationalStudents"),
        PUBLIC_DELETE("删除公共课批次","id"),
        HISTORY_IMPORT("导入历史课表",""),
        IMPORT("预检并导入教学任务","");
        final String label;
        final List<String> keys;
        Action(String label,String fields) {
            this.label=label;
            this.keys=fields.isEmpty()?List.of():List.of(fields.split(" "));
        }
        boolean supplementary(){return this==PUBLIC_IMPORT || this==HISTORY_IMPORT;}
        boolean scoped(){return switch(this) {
            case RULES,SEMESTER_CREATE,SEMESTER_CURRENT,SEMESTER_VISIBILITY,SEMESTER_DELETE,USER_CREATE,USER_UPDATE,USER_ROLE,USER_DELETE,TEACHER_CREATE,TEACHER_UPDATE,TEACHER_DELETE -> false;
            default -> true;
        };}
        String scope() {return scoped()?"所选学期":"全系统";}
    }
    public record Form(@NotNull UUID requestId,@NotBlank @Size(max=20) String semesterCode,
                       @NotNull Action action,@NotNull @Size(max=10) Map<@NotBlank String,@NotNull @Size(max=255) String> fields) {
        void check() {
            if(!action.keys.containsAll(fields.keySet()) || fields.values().stream().anyMatch(String::isBlank))
                throw invalid("包含无效或空白字段");
            if(action.keys.contains("id")) id();
            if(fields.size()==1 && fields.containsKey("id") && action.keys.size()>1)throw invalid("请指定要修改的字段");
        }
        String field(String key) {
            if(!fields.containsKey(key))throw invalid("请补充字段 "+key);
            return fields.get(key).strip();
        }
        String value(String key,String fallback) {return fields.containsKey(key)?field(key):fallback;}
        int number(String key) {
            try{return Integer.parseInt(field(key));}
            catch(NumberFormatException ex){throw invalid("请填写整数 "+key);}
        }
        int number(String key,int fallback) {return fields.containsKey(key)?number(key):fallback;}
        boolean bool(String key) {
            return switch(field(key)) {
                case "true" -> true;
                case "false" -> false;
                default -> throw invalid("请选择是或否 "+key);
            };
        }
        boolean bool(String key,boolean fallback){return fields.containsKey(key)?bool(key):fallback;}
        long id() {
            try {long id=Long.parseLong(field("id"));if(id>0)return id;}
            catch(NumberFormatException ignored) {}
            throw invalid("需要唯一的正整数编号");
        }
    }
    public record Proposal(Action action,Map<String,String> fields) {}
    public record Goal(@NotBlank @Size(max=500) String goal) {}
    public record ReviewControl(@NotBlank @Pattern(regexp="[a-f0-9]{64}") String digest) {}
    public record CountChange(String key,int before,int current) {}
    public record Drift(boolean stale,List<String> changes,List<CountChange> counts) {}
    public record Decision(@NotBlank @Pattern(regexp="[a-f0-9]{64}") String digest, @Size(max=72) String password) {
        @Override public String toString(){return "Decision[redacted]";}
    }
    public record Change(Object before,Object after,Function<String,Object> apply) {}
    public record View(UUID id,Action action,String semesterCode,String status,String digest,
                       String expiresAt,Object preview,Object receipt) {}
    public record Option(long id,String name) {}
    public record Tool(Action action,String label,List<String> fields,String scope) {}
}
