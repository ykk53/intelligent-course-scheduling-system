package com.icss.backend.modules.agent.service;

import java.util.*;

/** A yes/no reply is bound to the last actual server question, never an LLM-selected identity. */
public final class AgentIdentityConfirmation {
    private static final String EXIT="\n\n也可以说“取消查询”或新建会话。";
    private AgentIdentityConfirmation(){}
    public static Map<String,Object> offered(AgentRuntimeContexts.Context context,String answer,String nextStep) {
        if(!"confirm_identity".equals(nextStep) || context.identityGuards().size()!=1)return Map.of();
        var guard=context.identityGuards().get(0);var names=AgentReplyFacts.identityNames(guard);
        String question=AgentReplyFacts.identityQuestion(guard);
        if(names.size()!=1 || !(answer.equals(question) || answer.equals(question+EXIT)))return Map.of();
        return Map.of("semester_code",guard.get("semester_code"),"entity_type",guard.get("entity_type"),"query",guard.get("query"),"canonical_name",names.get(0));
    }
    public static Map<String,Object> affirmed(AgentRuntimeContexts.Context context,String input,Object response,
            List<Map<String,String>> recent,Map<String,Object> queryTask) {
        if(!AgentQueryMemory.acknowledgementWithoutChoice(input) || !(response instanceof Map<?,?> state)
                || !(state.get("last_reply") instanceof String answer) || recent.isEmpty())return Map.of();
        var last=recent.get(recent.size()-1);
        if(!"assistant".equals(last.get("role")) || !answer.equals(last.get("content")))return Map.of();
        Object binding=state.get("identity_confirmation");
        String phase=Objects.toString(state.get("next_step"),"");
        var offered=offered(context,answer,phase);
        if(offered.isEmpty() && binding==null && context.identityGuards().size()==1) {
            String question=AgentReplyFacts.identityQuestion(context.identityGuards().get(0));
            // Exact suffix observed in the deployed pre-binding conversation.
            // This is a statement about a future read, never a second question
            // or permission to create/execute an adjustment. No arbitrary suffix.
            if(answer.equals(question+"确认后我就去查晚间可用的时段"+EXIT))offered=offered(context,question,phase);
        }
        if(offered.isEmpty())return Map.of();
        if(binding!=null)return offered.equals(binding)?offered:Map.of();
        // Existing short-question sessions predate this binding. Only an exact
        // actual native question, a single guard/name and its same task semester
        // may migrate; generic capabilities/old tool reports cannot confirm.
        return Objects.equals(queryTask.get("semester_code"),offered.get("semester_code"))?offered:Map.of();
    }
}
