package dev.robomuseum;

import com.google.gson.Gson;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

/** A saved Minecraft building; the only continuously animated objects are the selected exhibit. */
public final class MuseumScene {
    private static final Gson JSON=new Gson();
    private MuseumScene(){}
    private static void command(ServerWorld world,String text){world.getServer().getCommandManager().executeWithPrefix(world.getServer().getCommandSource().withWorld(world).withSilent(),text);}
    private static void fill(ServerWorld w,int x1,int y1,int z1,int x2,int y2,int z2,String block){command(w,"fill "+x1+" "+y1+" "+z1+" "+x2+" "+y2+" "+z2+" minecraft:"+block);}
    public static void label(ServerWorld world,double x,double y,double z,String text,float scale,int color){
        String component=JSON.toJson(java.util.Map.of("text",text,"color",String.format("#%06x",color)));
        command(world,"summon minecraft:text_display "+x+" "+y+" "+z+" {Tags:[\"robomuseum\"],billboard:\"center\",alignment:\"center\",line_width:260,background:1073741824,shadow:1b,brightness:{block:15,sky:15},view_range:1.2f,text:"+JSON.toJson(component)+",transformation:{translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],scale:["+scale+"f,"+scale+"f,"+scale+"f]}}");
    }
    public static void build(ServerWorld world){
        var state=MuseumState.get(world);if(state.version>0)throw new IllegalArgumentException("此世界已有博物馆；现有展项和游玩状态已保留");
        for(int x=-3;x<=2;x++)for(int z=-4;z<=2;z++)world.getChunk(x,z);
        for(BlockPos p:BlockPos.iterate(new BlockPos(-35,64,-53),new BlockPos(35,79,35)))
            if(world.getBlockState(p).hasBlockEntity())throw new IllegalArgumentException("馆舍范围内有容器或方块实体："+p.toShortString());
        for(int y=65;y<=75;y+=5)fill(world,-35,y,-53,35,y+4,35,"air");
        fill(world,-35,64,-53,35,64,35,"polished_deepslate");
        fill(world,-35,76,-53,35,76,35,"smooth_quartz");
        fill(world,-35,65,-53,-35,75,35,"white_concrete");fill(world,35,65,-53,35,75,35,"white_concrete");
        fill(world,-35,65,-53,35,75,-53,"white_concrete");fill(world,-35,65,35,35,75,35,"white_concrete");
        fill(world,-7,65,35,7,72,35,"air");
        fill(world,-7,76,-12,7,76,25,"light_blue_stained_glass");
        for(int x:new int[]{-34,34})fill(world,x,64,-52,x,64,34,"oxidized_cut_copper");
        fill(world,-2,64,-50,2,64,32,"smooth_quartz");
        fill(world,0,64,-50,0,64,32,"cyan_concrete");
        for(int z:new int[]{-27,-3,21})fill(world,-33,64,z,33,64,z,"smooth_stone");
        for(int x:new int[]{-30,-10,10,30})for(int z:new int[]{-49,-25,-1,23}){
            fill(world,x,65,z,x,74,z,"quartz_pillar");fill(world,x,73,z,x,74,z,"sea_lantern");
        }
        for(int x:new int[]{-24,-12,0,12,24})for(int z:new int[]{-44,-20,4,28}){
            fill(world,x-1,75,z-1,x+1,75,z+1,"sea_lantern");
            fill(world,x,68,z,x,68,z,"light[level=15]");
        }
        // Invisible vanilla fill lights have no collision geometry or per-tick logic.
        for(int x=-30;x<=30;x+=6)for(int z=-48;z<=30;z+=6)
            fill(world,x,69,z,x,69,z,"light[level=15]");
        label(world,0,72,29,"HUMANOID\nMOTION MUSEUM",1.35f,0xe9fcff);
        label(world,0,68,27,"人形机器人运控技术博物馆\n低性能回放 · 同一套 G1 原始外观\n右键展台按钮开始体验",.55f,0x7de3e1);
        stage(world,1,-18,16,"01  从参考到身体\nARDY 生成 → SONIC 执行\n左：生成参考   右：物理执行记录\n观察挥手时的身体与脚",0x7de3e1);
        stage(world,2,18,16,"02  身体怎样起立\n左：生成参考   右：物理执行记录\n本样本从蹲姿初始化\n不代表从站立完成了下蹲",0xe6c68b);
        stage(world,3,-18,-8,"03  行走与转向\n左：生成参考   右：物理执行记录\n观察方向、落脚与轨迹偏差\n回放轨迹不参与现场碰撞",0x7de3e1);
        stage(world,4,18,-8,"04  跟踪准确 ≠ 听懂指令\n同指令 / 同种子 / 同生成器\n左：196 帧历史   右：52 帧历史\n行走 → 站立挥手，比较意图响应",0xe6c68b);
        spawn(world,1,"wave_reference",-21,66,15);spawn(world,1,"wave_executed",-15,66,15);
        spawn(world,2,"squat_reference",15,66,15);spawn(world,2,"squat_executed",21,66,15);
        spawn(world,3,"turn_reference",-21,66,-19);spawn(world,3,"turn_executed",-15,66,-19);
        spawn(world,4,"history196_executed",15,66,-19);spawn(world,4,"history52_executed",21,66,-19);
        for(var entry:RoboMuseum.BUTTONS.entrySet()){
            var p=entry.getKey();world.setBlockState(p.down(),Blocks.SMOOTH_QUARTZ.getDefaultState(),3);
            command(world,"setblock "+p.getX()+" "+p.getY()+" "+p.getZ()+" minecraft:stone_button[face=floor,facing=north]");
        }
        label(world,-3,67,11,"暂停 / 继续",.34f,0xffffff);label(world,0,67,11,"全部复位",.34f,0xffffff);
        label(world,3,67,11,"0.5× 慢放",.34f,0xffffff);label(world,6,67,11,"1× 正常",.34f,0xffffff);
        timeline(world);
        fill(world,-8,64,-50,8,64,-33,"light_gray_concrete");
        for(int x:new int[]{-8,8})fill(world,x,64,-50,x,64,-33,"cyan_concrete");
        label(world,0,72,-34,"LIVE LAB  ·  4060 / 8GB VRAM\n16GB+ 内存 · 单机器人按需运行",.75f,0x7de3e1);
        label(world,-4,67.3,-29,"启用实时 G1\n真实物理 / 全身控制",.38f,0x7de3e1);
        label(world,0,67.3,-29,"短程慢走\n随后请求站定",.38f,0xffffff);
        label(world,4,67.3,-29,"收起 G1\n释放实时计算",.38f,0xe6c68b);
        label(world,-21,69,-41,"项目 A · 单 G1 实时控制\n当前可体验：站立、定时慢走\n控制器在 CPU；显卡负责画面\n具体帧率随平台测量",.55f,0xe8fcff);
        label(world,21,69,-41,"项目 B · 预设语言动作\n设计中：缓存原编码器特征\nARDY 生成 + SONIC 执行\n8GB 显存峰值待实测",.55f,0xe6c68b);
        label(world,0,69,-51,"项目 C · 单人 G1 足球\n迁入与接触验收仍在另一任务进行\n本展馆暂未接入带球射门\n后续接入已验证的完整场景",.48f,0xe6c68b);
        state.version=1;state.markDirty();
        command(world,"setworldspawn 0 65 31 180");command(world,"gamerule doDaylightCycle false");command(world,"time set noon");
        command(world,"gamerule doWeatherCycle false");command(world,"weather clear");command(world,"gamerule doMobSpawning false");
        command(world,"gamerule doFireTick false");command(world,"gamerule randomTickSpeed 0");
        command(world,"gamerule spawnRadius 0");command(world,"gamerule keepInventory true");
        RoboMuseum.play(world,1,null);
    }
    private static void stage(ServerWorld w,int number,int x,int z,String title,int color){
        fill(w,x-7,65,number>=3?-22:z-6,x+7,65,z+3,"smooth_quartz");
        fill(w,x-7,65,z-6,x+7,65,z-6,number%2==0?"waxed_cut_copper":"cyan_concrete");
        label(w,x,70,z+1,title,.57f,color);
        label(w,x,67,z+7,"▶  右键播放 / 重播",.38f,0xffffff);
    }
    private static void spawn(ServerWorld w,int stage,String clip,double x,double y,double z){var e=new ReplayEntity(RoboMuseum.REPLAY,w);e.configure(clip,stage);e.setPosition(x,y,z);w.spawnEntity(e);}
    private static void timeline(ServerWorld w){
        label(w,-30,69,8,"2018 · DeepMimic\n动作捕捉 → 物理技能\n历史导览，未在本馆复现原方法",.48f,0xc8dce6);
        label(w,-30,69,-16,"2021 · AMP\n从动作数据学习风格先验\n历史导览，未在本馆复现原方法",.48f,0xc8dce6);
        label(w,30,69,8,"2025 · ASAP / BeyondMimic\n敏捷全身运动、跟踪与控制\n研究导览，非本馆真机验证",.48f,0xc8dce6);
        label(w,30,69,-16,"2026 · SONIC / ARDY\n通用跟踪 + 可交互动作生成\n本馆展示固定样本与执行记录",.48f,0xc8dce6);
    }
}
