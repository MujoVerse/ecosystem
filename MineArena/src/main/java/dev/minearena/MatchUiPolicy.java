package dev.minearena;

import java.util.Set;

/** A bounded semantic protocol, never an arbitrary command executor. */
public final class MatchUiPolicy {
    public static final Set<String> REFEREE=Set.of("ready","set","play","stop","resume","finish","half",
        "extra","shootout","goal","finishplay","waitshot","freeshot","finishshot","additional","stuck","refereetimeout");
    private MatchUiPolicy(){}
    public static boolean valid(String action,String robot,int value,int side,int other){
        if(action==null||robot==null||robot.length()>128||side<0||side>2||other<0||other>2)return false;
        return switch(action){
            case "refresh","clear" -> value==0&&side==0&&other==0&&robot.isEmpty();
            case "create" -> value>=1&&value<=5&&side==0&&other==0&&robot.matches("[a-z0-9_.-]{1,128}");
            case "slot" -> value>=1&&value<=20&&side>=1&&robot.isEmpty();
            default -> REFEREE.contains(action)&&value==0&&side<=1&&other==0&&robot.isEmpty();
        };
    }
    public static String next(String state,boolean stopped){
        if(stopped)return "resume";
        return switch(state){case "INITIAL"->"ready";case "READY"->"set";case "SET"->"play";default->"";};
    }
}
