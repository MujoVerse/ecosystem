package dev.minepilot.client;

/** Local input ownership; opening a pointer is independent of the server task. */
final class DriveInteractionState {
    enum Transition { NONE, OPEN_POINTER, CLOSE_POINTER, TAKEOVER }
    record Decision(Transition transition, int keys) {}
    private static final int DIRECTIONS = 15;
    private boolean pointerOpen, commandArmed, movementArmed, previousCommandDown;
    private int previousDirections;

    boolean pointerOpen() { return pointerOpen; }
    boolean freshMovement(int keys) {
        return movementArmed && ((keys & DIRECTIONS) & ~previousDirections) != 0;
    }

    Decision update(boolean commandDown, int keys, boolean manual, boolean protectedBody) {
        return update(commandDown,keys,manual,protectedBody,false);
    }

    Decision update(boolean commandDown, int keys, boolean manual, boolean protectedBody, boolean toggle) {
        int directions = keys & DIRECTIONS;
        boolean commandPress = commandDown && !previousCommandDown;
        previousCommandDown = commandDown;
        if (!commandDown) commandArmed = true;
        if (directions == 0) movementArmed = true;
        boolean freshMovement = freshMovement(keys);
        previousDirections = directions;
        if (protectedBody) {
            boolean wasOpen = pointerOpen;
            block();
            return new Decision(wasOpen ? Transition.CLOSE_POINTER : Transition.NONE, 0);
        }
        if (freshMovement && (!manual || pointerOpen)) {
            pointerOpen = false;
            commandArmed = !commandDown;
            return new Decision(Transition.TAKEOVER, keys);
        }
        if (pointerOpen && (toggle ? commandPress : !commandDown)) {
            pointerOpen = false;
            commandArmed = false;
            suppressMovement(keys);
            return new Decision(Transition.CLOSE_POINTER, 0);
        }
        if (commandDown && commandArmed && !pointerOpen && (!toggle || commandPress)) {
            pointerOpen = true;
            commandArmed = false;
            suppressMovement(keys);
            return new Decision(Transition.OPEN_POINTER, 0);
        }
        return new Decision(Transition.NONE, manual && !pointerOpen && movementArmed ? keys : 0);
    }

    void suppressMovement(int keys) {
        previousDirections = keys & DIRECTIONS;
        movementArmed = previousDirections == 0;
    }

    /** Explicit actions and focus changes require release before rearming. */
    void block() {
        pointerOpen = false;
        commandArmed = false;
        movementArmed = false;
        previousDirections = 0;
        previousCommandDown = true;
    }
}
