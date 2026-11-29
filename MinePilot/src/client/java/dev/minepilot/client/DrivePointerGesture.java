package dev.minepilot.client;

/** A release can submit only the gesture that began in the current pointer. */
final class DrivePointerGesture {
    enum Result { NONE, MOVE, POSE, SHOT, TOO_SHORT }
    private int button = -1;
    private double startX, startY;

    boolean begin(int button, double x, double y) {
        if (this.button != -1 || button < 0 || button > 1) return false;
        this.button = button;
        startX = x;
        startY = y;
        return true;
    }

    boolean shooting() { return button == 1; }
    boolean moving() { return button == 0; }
    boolean dragged(double x,double y) { return Math.hypot(x-startX,y-startY)>=12; }

    Result finish(int released, double x, double y, boolean allowed) {
        if (released != button || button == -1) return Result.NONE;
        int pressed = button;
        boolean dragged=dragged(x,y);
        cancel();
        if (!allowed) return Result.NONE;
        if (pressed == 0) return dragged ? Result.POSE : Result.MOVE;
        return dragged ? Result.SHOT : Result.TOO_SHORT;
    }

    void cancel() { button = -1; }
}
