package com.icss.backend.modules.schedule.solver;

/** Shared parsing keeps feasibility construction and scoring consistent. */
public final class TeacherPreferencePeriods {
    private TeacherPreferencePeriods() { }
    public static int[] parse(String label) {
        if(label==null || label.isBlank()) return null;
        String normalized=label.trim().replace(" ","");int dash=normalized.indexOf('-');
        try {
            int start=Integer.parseInt(dash<0?normalized:normalized.substring(0,dash));
            int end=dash<0?start:Integer.parseInt(normalized.substring(dash+1));
            return end<start?null:new int[]{start,end};
        } catch(NumberFormatException e) {return null;}
    }
    public static boolean forbidden(com.icss.backend.modules.schedule.entity.Lesson lesson,
            com.icss.backend.modules.schedule.entity.Timeslot slot,
            java.util.List<com.icss.backend.modules.schedule.entity.TeacherPreference> preferences) {
        for(var preference:preferences) {
            if(preference.getPreferenceLevel()==null || preference.getPreferenceLevel()>=0 || preference.getTeacher()==null
                    || !java.util.Objects.equals(preference.getTeacher().getId(),lesson.getTeacherId())
                    || !java.util.Objects.equals(preference.getDayOfWeek(),slot.getDayOfWeek())) continue;
            int[] range=parse(preference.getPeriodLabel());
            if(range!=null && slot.getPeriodNumber()<=range[1] && slot.getPeriodNumber()+lesson.getSpanUnits()-1>=range[0]) return true;
        }
        return false;
    }
}
