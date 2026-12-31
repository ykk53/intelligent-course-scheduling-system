package com.icss.backend.modules.agent.service;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Apply turn controls before resuming pending business work. */
public final class AgentTurnPolicy {
    private static final Pattern NEGATIVE = Pattern.compile("(?:不需要|不想|不用|不要|先别|别|暂不|暂时不|先不|不(?=改|调|排|执行|开始|启动|换)|取消|停止|暂停)[^，。！？；,!?;\\n]{0,120}(?:开始|启动|排课|调课|调整|修改|执行|改到|调到|换到|移动|交换|换课|撤销|改|调|排)");
    private static final Pattern CANCEL = Pattern.compile("取消|算了|不用了|不弄了|先等等|等一下|停一下|先别|先不(?:改|调|排|执行)|暂停|停止");
    private static final Pattern ROOM = Pattern.compile("(?:换|改|调|更换|调整|修改|安排|分配).{0,8}(?:教室|地点)|(?:教室|地点).{0,8}(?:换|改|调整|修改)");
    private static final Pattern IGNORE_ROOM = Pattern.compile("不用管|不管|不用换|不要换|不换|不调整|不用调整|不涉及|忽略|无需|不用改|不要改|不改");
    private AgentTurnPolicy() { }

    public static boolean explicitUndo(String text) {
        return text!=null && !cancellation(text) && text.matches("\\s*(?:请|帮我)?(?:撤销|撤回|恢复)(?:上一次调课|上次调课|上一批|上一次|刚才的调课|最近一次调课|上一次换课|上次换课|刚才的换课|上一批调课)\\s*[。！!]?\\s*");
    }

    public static boolean cancellation(String text) {
        return text != null && (NEGATIVE.matcher(text).find() || CANCEL.matcher(text).find());
    }

    public static String effectivePrompt(String text) {
        if (text == null) return "";
        return Arrays.stream(text.split("[，。！？；,!?;\\n]|但是|不过|然后|而是"))
                .map(String::trim).filter(s -> !s.isEmpty())
                .filter(s -> !NEGATIVE.matcher(s).find())
                .filter(s -> !s.matches("(?:请)?(?:取消|算了|先别执行|先不执行|停止|暂停)(?:刚才的?|此次|这次|那个|操作|调课|调整|排课|吧|了|谢谢)*"))
                .collect(Collectors.joining("，"));
    }

    public static boolean roomChange(String text) {
        return text != null && Arrays.stream(text.split("[，。！？；,!?;\\n]"))
                .anyMatch(s -> ROOM.matcher(s).find() && !IGNORE_ROOM.matcher(s).find());
    }

    public static boolean taskSwitch(String text) {
        return text != null && Pattern.compile("查询|查一下|查看|看看|搜索|课表|分析|对比|进度|你能做什么|能做什么").matcher(text).find()
                && !Pattern.compile("改到|调到|换到|移到|挪到|交换|互换|换课").matcher(effectivePrompt(text)).find();
    }

    public static boolean explicitStart(String text) {
        if(text==null || Pattern.compile("(?:开始|启动|重新)(?:自动)?排课\\s*[？?]").matcher(text).find())return false;
        Pattern command=Pattern.compile("(?:(?:请|帮我|麻烦|现在|立即|马上|直接|确认|那就|好的|好|我想|我要|可以|为|给|在|针对|本学期|当前学期|这个学期|学期|\\s))*"
                +"(?:(?:开始|启动|重新开始|重新启动|重新)(?:自动)?排课|自动排课|创建排课(?:任务)?)"
                +"(?:吧|了|一下|任务|谢谢|请执行|\\s)*");
        return Arrays.stream(text.split("[，。！？；,!?;\\n]|但是|不过|然后|而是")).anyMatch(s ->
                command.matcher(s.trim().replaceAll("20\\d{2}-20\\d{2}-[12]", "")).matches() && !NEGATIVE.matcher(s).find());
    }
}
