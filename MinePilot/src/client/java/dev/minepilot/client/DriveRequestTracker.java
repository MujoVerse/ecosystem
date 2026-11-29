package dev.minepilot.client;

/** Matches a task response to its session and sequence, never to a later heartbeat. */
final class DriveRequestTracker {
    enum Phase { IDLE, REQUESTING, RECEIVED, APPLIED, REJECTED, TIMED_OUT, SUPERSEDED }
    static final long TIMEOUT_MS = 8_000;
    private long session, sequence, started;
    private String action = "", result = "";
    private Phase phase = Phase.IDLE;
    private long taskSession, taskSequence=-1;
    private String taskState="";

    void begin(long session, long sequence, String action, long now) {
        this.session = session;
        this.sequence = sequence;
        this.action = action;
        this.started = now;
        result = "";
        phase = Phase.REQUESTING;
    }

    boolean update(long session, long responseSequence, String result, long appliedSequence, long now) {
        if (!pending()) return false;
        Phase previous = phase;
        if (session != this.session || responseSequence > sequence) {
            phase = Phase.SUPERSEDED;
        } else if (responseSequence == sequence && !result.isEmpty()) {
            this.result = result;
            if (!"accepted".equals(result)) phase = Phase.REJECTED;
            else if (appliedSequence >= sequence) phase = Phase.APPLIED;
            else phase = Phase.RECEIVED;
        }
        if (pending() && now - started >= TIMEOUT_MS) phase = Phase.TIMED_OUT;
        return previous != phase;
    }

    boolean pending() { return phase == Phase.REQUESTING || phase == Phase.RECEIVED; }
    Phase phase() { return phase; }
    String action() { return action; }
    String result() { return result; }
    long sequence() { return sequence; }
    /** Terminal state belongs to the accepted task, not the most recent (possibly rejected) action. */
    boolean updateTask(long session,long sequence,String state) {
        if(session<taskSession)return false;
        if(taskSession!=session){taskSession=session;taskSequence=-1;taskState="";}
        if(sequence<taskSequence||sequence<0)return false;
        if(sequence==taskSequence&&terminal(taskState))return false;
        boolean changed=sequence!=taskSequence||!state.equals(taskState);
        taskSequence=sequence;taskState=state;
        return changed;
    }
    private static boolean terminal(String state){
        return switch(state){case "reached","completed","cancelled","superseded","interrupted","unknown"->true;default->false;};
    }
    String taskState(){return taskState;}
    long taskSequence(){return taskSequence;}
    void clearRequest() { phase = Phase.IDLE; action = ""; result = ""; }
    void clear() {clearRequest();taskSession=0;taskSequence=-1;taskState="";}
}
