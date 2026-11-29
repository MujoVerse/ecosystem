package dev.mujobots.script;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/** Client-independent parsing and state for scripted input, exercised without a window. */
public final class InputSteps {
    private InputSteps() {}
    public record Key(String translation,boolean down) {
        public static Key parse(JsonObject step) {
            if(!step.has("key")||!step.get("key").isJsonPrimitive()||!step.getAsJsonPrimitive("key").isString()
                ||step.get("key").getAsString().isBlank()||!step.has("down")||!step.get("down").isJsonPrimitive()
                ||!step.getAsJsonPrimitive("down").isBoolean())
                throw new IllegalArgumentException("Key step needs a translation key and boolean down");
            return new Key(step.get("key").getAsString(),step.get("down").getAsBoolean());
        }
    }
    public static final class HeldKeys {
        private final Set<String> held=new LinkedHashSet<>();
        public void apply(Key change,BiConsumer<String,Boolean> input) {
            if(change.down()) {
                if(held.contains(change.translation()))return;
                input.accept(change.translation(),true);held.add(change.translation());
            } else if(held.remove(change.translation()))input.accept(change.translation(),false);
        }
        public void releaseAll(BiConsumer<String,Boolean> input) {
            for(String key:List.copyOf(held)){held.remove(key);input.accept(key,false);}
        }
    }
    public record Angles(double yaw,double pitch) {}
    private record Frame(double seconds,Angles angles) {}
    public static final class Look {
        private final List<Frame> keys;
        private Look(List<Frame> keys){this.keys=List.copyOf(keys);}
        /** Array: seconds/yaw/pitch keyframes. Object: target yaw/pitch, duration in seconds. */
        public static Look parse(JsonElement spec,Angles initial) {
            var keys=new ArrayList<Frame>();
            if(spec.isJsonObject()) {
                JsonObject target=spec.getAsJsonObject();
                double duration=number(target,"duration");
                if(duration<0)throw new IllegalArgumentException("Look duration must be nonnegative");
                Angles end=angles(target);
                if(target.has("relative")&&target.get("relative").getAsBoolean())end=new Angles(initial.yaw()+end.yaw(),Math.clamp(initial.pitch()+end.pitch(),-90,90));
                if(duration>0)keys.add(new Frame(0,initial));
                keys.add(new Frame(duration,end));
            } else {
                for(JsonElement value:spec.getAsJsonArray()) {
                    var key=value.getAsJsonObject();double seconds=number(key,"t");
                    if(seconds<0||!keys.isEmpty()&&seconds<=keys.getLast().seconds())
                        throw new IllegalArgumentException("Look keyframe times must increase from zero");
                    keys.add(new Frame(seconds,angles(key)));
                }
                if(keys.isEmpty())throw new IllegalArgumentException("Look needs a keyframe");
                if(keys.getFirst().seconds()>0)keys.addFirst(new Frame(0,initial));
            }
            // Unwrap each segment once so crossing -180/180 takes the short turn.
            for(int i=1;i<keys.size();i++) {
                Frame previous=keys.get(i-1),key=keys.get(i);
                double delta=wrap(key.angles().yaw()-previous.angles().yaw());
                keys.set(i,new Frame(key.seconds(),new Angles(previous.angles().yaw()+delta,key.angles().pitch())));
            }
            return new Look(keys);
        }
        private static double number(JsonObject object,String name) {
            double value=object.get(name).getAsDouble();
            if(!Double.isFinite(value))throw new IllegalArgumentException("Non-finite look "+name);
            return value;
        }
        private static Angles angles(JsonObject value){return new Angles(number(value,"yaw"),Math.clamp(number(value,"pitch"),-90,90));}
        public double duration(){return keys.getLast().seconds();}
        public Angles sample(double seconds) {
            if(seconds<=keys.getFirst().seconds())return keys.getFirst().angles();
            for(int i=1;i<keys.size();i++) {
                Frame a=keys.get(i-1),b=keys.get(i);
                if(seconds>b.seconds())continue;
                double t=Math.clamp((seconds-a.seconds())/(b.seconds()-a.seconds()),0,1);
                t=t*t*(3-2*t);
                return new Angles(a.angles().yaw()+(b.angles().yaw()-a.angles().yaw())*t,
                    a.angles().pitch()+(b.angles().pitch()-a.angles().pitch())*t);
            }
            return keys.getLast().angles();
        }
    }
    public static double wrap(double degrees){return degrees-Math.floor((degrees+180)/360)*360;}
}
