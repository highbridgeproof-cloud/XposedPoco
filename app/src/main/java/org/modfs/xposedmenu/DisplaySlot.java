package org.modfs.xposedmenu;

public class DisplaySlot {
    public final int displayId;

    public String packageName;
    public String taskId;
    public boolean busy;

    public DisplaySlot(int displayId) {
        this.displayId = displayId;
        this.busy = false;
    }

    public boolean isFree() {
        return !busy;
    }

    public void assign(String packageName, String taskId) {
        this.packageName = packageName;
        this.taskId = taskId;
        this.busy = true;
    }

    public void release() {
        this.packageName = null;
        this.taskId = null;
        this.busy = false;
    }
}