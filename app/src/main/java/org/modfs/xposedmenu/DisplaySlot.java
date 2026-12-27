
package org.modfs.xposedmenu;

public class DisplaySlot {
    public enum State {
        FREE,
        LAUNCHING,
        WAITING_AGENT,
        RUNNING,
        STOPPING
    }

    public final int displayId;

    public String packageName;
    public String taskId;
    public State state = State.FREE;

    public DisplaySlot(int displayId) {
        this.displayId = displayId;
    }

    public boolean isFree() {
        return state == State.FREE;
    }

    public boolean isBusy() {
        return state != State.FREE;
    }

    public void assign(String packageName, String taskId) {
        this.packageName = packageName;
        this.taskId = taskId;
        this.state = State.LAUNCHING;
    }

    public void release() {
        packageName = null;
        taskId = null;
        state = State.FREE;
    }
}
