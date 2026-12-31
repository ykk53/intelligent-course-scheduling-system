package com.icss.backend.modules.agent.task;

import com.icss.backend.modules.system.dto.UserCreateRequest;
import com.icss.backend.modules.system.service.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.icss.backend.modules.agent.task.Operation.*;
import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

/** Changes to shared identities require a separate decision for each record. */
@Service
class DirectoryOperations {
    private final JdbcTemplate db;
    private final UserService users;
    DirectoryOperations(JdbcTemplate db,UserService users){this.db=db;this.users=users;}

    private record Teacher(long id,String name,String number,String title) {}
    private Teacher teacher(long id) {
        return db.query("SELECT id,name,teacher_no,title FROM teacher WHERE is_active=1 AND id=? FOR UPDATE",
                (r,n)->new Teacher(id,r.getString(2),r.getString(3),r.getString(4)),id)
                .stream().findFirst().orElseThrow(()->invalid("教师不存在"));
    }
    private boolean exists(String sql,Object... args){return !db.queryForList(sql,args).isEmpty();}
    Change teachers(Form f) {
        boolean create=f.action()==Action.TEACHER_CREATE;
        long id=create?0:f.id();
        var old=create?new Teacher(0,"",null,null):teacher(id);
        boolean remove=f.action()==Action.TEACHER_DELETE;
        String name=create?f.field("name"):f.value("name",old.name());
        String number=f.value("number",old.number()),title=f.value("title",old.title());
        if(name.length()>100 || name.equalsIgnoreCase("unknown") || number!=null && number.length()>50 || title!=null && title.length()>50)
            throw invalid("教师姓名、工号或职称无效");
        if(!create && (remove || !old.name().equals(name)) &&
                (exists("SELECT id FROM course WHERE teacher_name=? LIMIT 1 FOR UPDATE",old.name())
                || exists("SELECT id FROM teaching_task WHERE teacher_id=? LIMIT 1 FOR UPDATE",id)
                || exists("SELECT id FROM teacher_preference WHERE teacher_id=? LIMIT 1 FOR UPDATE",id)))
            throw invalid("教师仍有关联课程、教学任务或偏好，不能改名或删除");
        if(!remove && exists("SELECT id FROM teacher WHERE id<>? AND ((name=? AND is_active=1) OR teacher_no=?) FOR UPDATE",id,name,number))
            throw invalid("教师姓名或工号重复，请核对");
        return new Change(create?"未登记":old,remove?"删除教师":new Teacher(id,name,number,title),ignored->{
            if(remove) {
                db.update("DELETE FROM teacher WHERE id=?",id);
                return Map.of("deleted",id);
            }
            if(create) {
                db.update("INSERT INTO teacher(name,teacher_no,title,is_active) VALUES(?,?,?,1)",name,number,title);
                return teacher(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
            }
            db.update("UPDATE teacher SET name=?,teacher_no=?,title=? WHERE id=?",name,number,title,id);
            return teacher(id);
        });
    }

    private record Account(long id,String username,String displayName,boolean enabled,List<String> roles) {}
    private Account account(long id) {
        var roles=db.queryForList("SELECT r.role_code FROM sys_user_role ur JOIN sys_role r ON r.id=ur.role_id WHERE ur.user_id=? ORDER BY r.role_code FOR UPDATE",String.class,id);
        return db.query("SELECT username,display_name,is_enabled FROM sys_user WHERE id=? FOR UPDATE",
                (r,n)->new Account(id,r.getString(1),r.getString(2),r.getBoolean(3),roles.isEmpty()?List.of("USER"):roles),id)
                .stream().findFirst().orElseThrow(()->invalid("账号不存在"));
    }
    private void role(long id,String value) {
        db.update("DELETE FROM sys_user_role WHERE user_id=?",id);
        if(db.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE role_code=?",id,value)!=1)
            throw invalid("角色未配置");
    }
    Change accounts(Form f,long actor) {
        if(f.action()==Action.USER_CREATE) {
            String login=f.field("username"),display=f.field("displayName");
            if(!login.matches("[a-zA-Z0-9_.-]{1,64}") || display.length()>100 ||
                    exists("SELECT id FROM sys_user WHERE username=? FOR UPDATE",login))throw invalid("账号已存在或格式无效");
            return new Change("未登记",new Account(0,login,display,true,List.of("USER")),password->{
                if(password==null || password.isBlank() || password.length()<10 || password.startsWith("$2") ||
                        password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
                    throw invalid("请单独填写至少 10 个字符且不超过 72 字节的初始密码");
                var req=new UserCreateRequest();
                req.setUsername(login);req.setDisplayName(display);req.setPasswordHash(password);
                long id=users.createUser(req).getId();
                role(id,"USER");
                return account(id);
            });
        }
        long id=f.id();
        if(id==actor)throw invalid("不能通过助手变更自己的账号");
        var old=account(id);
        if(f.action()==Action.USER_DELETE) {
            return new Change(old,"永久删除账号，有关联记录时将阻止删除",ignored->{
                db.update("DELETE FROM sys_user_role WHERE user_id=?",id);
                db.update("DELETE FROM sys_user WHERE id=?",id);
                return Map.of("deleted",id);
            });
        }
        if(f.action()==Action.USER_ROLE) {
            String value=f.field("role");
            if(!Set.of("ADMIN","USER").contains(value))throw invalid("角色无效");
            return new Change(old,Map.of("roles",List.of(value)),ignored->{role(id,value);return account(id);});
        }
        String display=f.value("displayName",old.displayName());
        boolean enabled=f.bool("enabled",old.enabled());
        if(display.length()>100)throw invalid("显示名过长");
        return new Change(old,new Account(id,old.username(),display,enabled,old.roles()),ignored->{
            db.update("UPDATE sys_user SET display_name=?,is_enabled=? WHERE id=?",display,enabled,id);
            return account(id);
        });
    }
}
