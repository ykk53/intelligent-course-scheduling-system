package com.icss.backend.modules.schedule.dto;

import java.util.ArrayList;
import java.util.List;

public class ScheduleDraftDiffVO {

    private int fromSlot;
    private int toSlot;
    private String fromName;
    private String toName;
    private long fromVersion;
    private long toVersion;
    private int fromCourseCount;
    private int toCourseCount;
    private int addedCount;
    private int removedCount;
    private int movedCount;
    private List<ScheduleDraftChangeVO> added = new ArrayList<>();
    private List<ScheduleDraftChangeVO> removed = new ArrayList<>();
    private List<ScheduleDraftChangeVO> moved = new ArrayList<>();
    private List<String> affectedTeachers = new ArrayList<>();
    private List<String> affectedClasses = new ArrayList<>();
    private boolean rulesChanged;
    private String message;

    public int getFromSlot() {
        return fromSlot;
    }

    public void setFromSlot(int fromSlot) {
        this.fromSlot = fromSlot;
    }

    public int getToSlot() {
        return toSlot;
    }

    public void setToSlot(int toSlot) {
        this.toSlot = toSlot;
    }

    public String getFromName() {
        return fromName;
    }

    public void setFromName(String fromName) {
        this.fromName = fromName;
    }

    public String getToName() {
        return toName;
    }

    public void setToName(String toName) {
        this.toName = toName;
    }

    public long getFromVersion() {
        return fromVersion;
    }

    public void setFromVersion(long fromVersion) {
        this.fromVersion = fromVersion;
    }

    public long getToVersion() {
        return toVersion;
    }

    public void setToVersion(long toVersion) {
        this.toVersion = toVersion;
    }

    public int getFromCourseCount() {
        return fromCourseCount;
    }

    public void setFromCourseCount(int fromCourseCount) {
        this.fromCourseCount = fromCourseCount;
    }

    public int getToCourseCount() {
        return toCourseCount;
    }

    public void setToCourseCount(int toCourseCount) {
        this.toCourseCount = toCourseCount;
    }

    public int getAddedCount() {
        return addedCount;
    }

    public void setAddedCount(int addedCount) {
        this.addedCount = addedCount;
    }

    public int getRemovedCount() {
        return removedCount;
    }

    public void setRemovedCount(int removedCount) {
        this.removedCount = removedCount;
    }

    public int getMovedCount() {
        return movedCount;
    }

    public void setMovedCount(int movedCount) {
        this.movedCount = movedCount;
    }

    public List<ScheduleDraftChangeVO> getAdded() {
        return added;
    }

    public void setAdded(List<ScheduleDraftChangeVO> added) {
        this.added = added;
    }

    public List<ScheduleDraftChangeVO> getRemoved() {
        return removed;
    }

    public void setRemoved(List<ScheduleDraftChangeVO> removed) {
        this.removed = removed;
    }

    public List<ScheduleDraftChangeVO> getMoved() {
        return moved;
    }

    public void setMoved(List<ScheduleDraftChangeVO> moved) {
        this.moved = moved;
    }

    public List<String> getAffectedTeachers() {
        return affectedTeachers;
    }

    public void setAffectedTeachers(List<String> affectedTeachers) {
        this.affectedTeachers = affectedTeachers;
    }

    public List<String> getAffectedClasses() {
        return affectedClasses;
    }

    public void setAffectedClasses(List<String> affectedClasses) {
        this.affectedClasses = affectedClasses;
    }

    public boolean isRulesChanged() {
        return rulesChanged;
    }

    public void setRulesChanged(boolean rulesChanged) {
        this.rulesChanged = rulesChanged;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
