package dev.mujobots.remote;

import dev.mujobots.api.FootballAction;
import dev.mujobots.api.FootballCapabilities;
import dev.mujobots.api.RobotCapabilities;
import java.util.ArrayList;
import java.util.List;

/** Default remote presentation for existing packs. Presentation never grants extra capabilities. */
public final class RemoteControls {
    public record Control(String id,double minimum,double maximum) {}
    private RemoteControls() {}
    public static List<Control> of(RobotCapabilities c,FootballCapabilities football) {
        var controls=new ArrayList<Control>();
        if(c.walking()) {
            if(c.minimumForward()<0||c.maximumForward()>0)controls.add(new Control("forward",c.minimumForward(),c.maximumForward()));
            if(c.maximumLateral()>0)controls.add(new Control("lateral",-c.maximumLateral(),c.maximumLateral()));
        }
        if(c.maximumYawRate()>0)controls.add(new Control("turn",-c.maximumYawRate(),c.maximumYawRate()));
        if(c.maximumHeadYaw()>c.minimumHeadYaw())controls.add(new Control("head_yaw",c.minimumHeadYaw(),c.maximumHeadYaw()));
        if(c.maximumHeadPitch()>c.minimumHeadPitch())controls.add(new Control("head_pitch",c.minimumHeadPitch(),c.maximumHeadPitch()));
        if(c.recovery())controls.add(new Control("recover",0,1));
        for(var action:FootballAction.values()) {
            var speed=football.actions().get(action);
            if(speed!=null)controls.add(new Control(action.name().toLowerCase(java.util.Locale.ROOT),speed.minimum(),speed.maximum()));
        }
        return List.copyOf(controls);
    }
    public static boolean validInput(double forward,double lateral,double turn,double yaw,double pitch) {
        return Double.isFinite(forward)&&Double.isFinite(lateral)&&Double.isFinite(turn)
            &&Double.isFinite(yaw)&&Double.isFinite(pitch)
            &&Math.abs(forward)<=1&&Math.abs(lateral)<=1&&Math.abs(turn)<=1;
    }
    public static double axis(double intent,double minimum,double maximum) {
        return intent>=0?intent*Math.max(0,maximum):-intent*Math.min(0,minimum);
    }
}
