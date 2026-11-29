package dev.mujobots.api;

/** Optional cosmetic identity. Set on the server; synchronised to clients with the pose stream. */
public interface RobotAppearance {
    /** Set the body colour ({@code 0xRRGGBB}) and player number; number 0 hides it. */
    void appearance(int rgb,int number);
    int bodyColor();
    int playerNumber();
}
