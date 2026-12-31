package com.icss.backend.modules.schedule.solver;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Server-owned budgets; these are never accepted from an ordinary scheduling request. */
@Component
@ConfigurationProperties(prefix="schedule.solve")
public class ScheduleSolveTuning {
    private int budgetSeconds=120;
    private int feasibilitySeconds=45;
    private int unimprovedSeconds=10;
    private String strategy="staged";
    private boolean warmStartEnabled=true;
    public boolean isWarmStartEnabled(){return warmStartEnabled;}
    public void setWarmStartEnabled(boolean value){warmStartEnabled=value;}
    public int getBudgetSeconds(){return budgetSeconds;}
    public void setBudgetSeconds(int value){if(value<1 || value>600)throw new IllegalArgumentException("budgetSeconds must be 1..600");budgetSeconds=value;}
    public int getFeasibilitySeconds(){return feasibilitySeconds;}
    public void setFeasibilitySeconds(int value){if(value<0 || value>300)throw new IllegalArgumentException("feasibilitySeconds must be 0..300");feasibilitySeconds=value;}
    public int getUnimprovedSeconds(){return unimprovedSeconds;}
    public void setUnimprovedSeconds(int value){if(value<1 || value>120)throw new IllegalArgumentException("unimprovedSeconds must be 1..120");unimprovedSeconds=value;}
    public String getStrategy(){return strategy;}
    public void setStrategy(String value){if(!"legacy".equals(value) && !"staged".equals(value))throw new IllegalArgumentException("Unknown solve strategy");strategy=value;}
}
