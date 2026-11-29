package dev.minearena.gc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The official robot-facing wire layout. v19 remains readable for existing team tools. */
public record GameControlPacket(int version,int packetNumber,int playersPerTeam,int division,boolean stopped,
        int phase,int state,int setPlay,boolean firstHalf,int kickingTeam,int secondsRemaining,int secondaryTime,
        List<Team> teams) {
    public record Player(int penalty,int secondsRemaining,int cautions,int warnings) {}
    public record Team(int number,int bodyColor,int keeperColor,int keeper,int score,int penaltyShot,int shotMask,
                       int messageBudget,List<Player> players) {}
    public static GameControlPacket decode(byte[] data,boolean monitor) {
        if(data.length<18) throw new IllegalArgumentException("Short GameController packet");
        ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic=new byte[4];b.get(magic);String header=new String(magic,StandardCharsets.US_ASCII);
        if(!header.equals(monitor?"RGTD":"RGme")) throw new IllegalArgumentException("Unexpected GC channel "+header);
        int version=u8(b),number=u8(b),players=u8(b),division=u8(b),stopped=u8(b),phase=u8(b),state=u8(b),play=u8(b),half=u8(b),kicking=u8(b);
        if((version!=19&&version!=20)||data.length!=(version==20?158:198)||players<1||players>20||division>2||stopped>1||phase>3||state>4||play>6||half>1)
            throw new IllegalArgumentException("Invalid GameController layout or enum");
        int seconds=b.getShort(),secondary=b.getShort();List<Team> teams=new ArrayList<>();
        for(int t=0;t<2;t++) {
            int id=u8(b),color=u8(b),keeperColor=u8(b),keeper=u8(b),score=u8(b),shots=u8(b),mask=Short.toUnsignedInt(b.getShort()),budget=Short.toUnsignedInt(b.getShort());
            List<Player> roster=new ArrayList<>();
            for(int p=0;p<20;p++) {int penalty=u8(b),remaining=u8(b),warnings=version==19?u8(b):0;int cautions=u8(b);roster.add(new Player(penalty,remaining,cautions,warnings));}
            teams.add(new Team(id,color,keeperColor,keeper,score,shots,mask,budget,List.copyOf(roster)));
        }
        if(teams.get(0).number()==teams.get(1).number())throw new IllegalArgumentException("GC teams must differ");
        return new GameControlPacket(version,number,players,division,stopped!=0,phase,state,play,half!=0,kicking,seconds,secondary,List.copyOf(teams));
    }
    private static int u8(ByteBuffer b){return Byte.toUnsignedInt(b.get());}
    public Team team(int number){return teams.stream().filter(t->t.number()==number).findFirst().orElseThrow();}
    public boolean walkingAllowed(int team,int player){return !stopped&&phase!=3&&(state==1||state==3)&&team(team).players().get(player-1).penalty()==0;}
    public boolean ballTasksAllowed(int team,int player){return walkingAllowed(team,player)&&state==3;}
    public String stateName(){return new String[]{"INITIAL","READY","SET","PLAYING","FINISHED"}[state];}
}
