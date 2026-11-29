package dev.mujobots.controller.policy;

import dev.mujobots.api.*;
import dev.mujobots.controller.NativeBodyController;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.recording.*;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.*;
import dev.mujocraft.world.PhysicsWorld;
import net.minecraft.nbt.*;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.*;
import java.util.*;
import java.util.function.Consumer;

/** Generic observation -> ONNX -> position targets/PD, at the pack's cadence. */
public final class PolicyController extends NativeBodyController implements LocomotionHandoff,RefereeResettable {
    private final PolicyPack pack;
    private final PolicySpec spec;
    private PolicyObservation observationBuilder;
    private PolicyInference inference;
    private PolicyInference ballInference;
    private java.util.function.Supplier<PolicyInference> inferenceLoader;
    private String failure;
    private boolean restoreWarning;
    private String[] actuatorNames;
    private boolean layoutValid;
    private final double[] actionClip;
    private final double actionFilter;
    private final double[] command=new double[3];
    private double[] targets;
    private float[] lastAction;
    private int countdown;
    private long policySteps;
    private Vec3d anchor=Vec3d.ZERO;
    private RobotControlSource controlSource;
    private RobotProprioception proprioception;
    private Consumer<Sample> observer;
    private CyclicPolicy cyclic;
    private BoosterRecoveryController recovery;
    private NbtCompound savedRecovery;
    private final String policyContract;
    private final BallSkill externalSkill;
    private final String externalProviderId;
    private final boolean embeddedBallAllowed;
    private final FootballCapabilities footballCapabilities;
    private final RobotCapabilities capabilities;
    private NbtCompound savedBallSkill;
    private String savedBallProvider="";
    private boolean shooting;
    private long externalInferences;
    private long priorPolicySteps,priorBallSkillSteps;
    private Vec3d refereeFeet;
    private float refereeYaw;
    private UUID targetBall;
    private UUID completedBall;
    private FootballAction completedAction;
    private double targetHeading,targetSpeed;
    private FootballAction targetAction=FootballAction.SHOOT;
    private int targetFoot;
    private double[] soleMidpoint=new double[3];
    private String[] soleBodies;
    private double[][] soleOffsets;
    public record Sample(long native_step,double time,double[] root,double[] q,double[] dq,float[] last_action,
                         double[] command,float[] observation,float[] action,double[] targets,double[] scene_anchor_minecraft,
                         Map<String,Object> phase,double[] ball,double sole_height_difference,boolean ball_model) {}

    public PolicyController(RobotEntity entity,RobotDefinition definition) {
        this(entity,definition,BallSkills.installed());
    }
    /** Explicit registry for isolated provider integrations; entity ownership still belongs to the host. */
    public PolicyController(RobotEntity entity,RobotDefinition definition,BallSkills skills) {
        super(entity,definition,0);
        pack=PolicyControllerKind.pack(definition);spec=pack.spec;
        policyContract=pack.contractId;
        var provider=skills.provider(definition);
        externalProviderId=provider.map(BallSkillProvider::id).orElse("");
        embeddedBallAllowed=definition.string("football_provider","default").equals("default");
        footballCapabilities=skills.capabilities(definition,spec.capabilities);
        capabilities=spec.capabilities.withFootball(footballCapabilities);
        externalSkill=provider.map(p->p.create(definition)).orElse(null);
        PolicySpec.check(externalSkill==null||!spec.positionActuation,"External football provider requires torque actuation");
        actionClip=PolicySpec.range(spec.action,"clip");actionFilter=spec.action.has("filter")?spec.action.get("filter").getAsDouble():1;
        System.arraycopy(spec.initialPose,0,rootState,0,7);
        resetLocomotion();
    }
    private void resetLocomotion() {
        Arrays.fill(command,0);
        targets=spec.defaults.clone();if(spec.floatAction)for(int i=0;i<targets.length;i++)targets[i]=(float)targets[i];
        lastAction=new float[spec.actionJoints.length];
        observationBuilder=new PolicyObservation(spec);
        countdown=spec.data.has("initial_inference")&&spec.data.get("initial_inference").getAsString().equals("last_substep")?spec.period-1:0;
        policySteps=0;
        if(spec.cyclic){cyclic=new CyclicPolicy(spec);cyclic.trace(observer!=null);if(inference!=null)cyclic.initialize(inference,ballInference);}
    }
    public PolicySpec spec(){return spec;}
    /** Trusted test/diagnostic hook; no trace buffering or file I/O in ordinary stepping. */
    public void observeInferences(Consumer<Sample> observer){this.observer=observer;if(cyclic!=null)cyclic.trace(observer!=null);}
    /** Trusted fault-injection hook, configured before joining the native scene. */
    public void initializeInferenceWith(java.util.function.Supplier<PolicyInference> loader) {
        PolicySpec.check(physicsSteps==0,"inference loader must be configured before initialization");inferenceLoader=loader;
    }
    @Override protected String[] localBodies(){return spec.bodies;}
    @Override public RobotModel model() {
        if(model==null) {
            model=new RobotModel("robot_"+getUuidAsString().replace('-','_')+"_",pack.modelPath(),spec.rootBody);
            jointNames=Arrays.stream(spec.joints).map(model::qualified).toArray(String[]::new);
            bodyNames=Arrays.stream(spec.bodies).map(model::qualified).toArray(String[]::new);
            actuatorNames=Arrays.stream(spec.actuators).map(model::qualified).toArray(String[]::new);
            if(spec.cyclic||definition.data().has("sole_frames")) {
                var soles=spec.cyclic?spec.observation.getAsJsonObject("phase").getAsJsonArray("soles"):definition.data().getAsJsonArray("sole_frames");
                soleBodies=new String[2];soleOffsets=new double[2][];
                for(int i=0;i<2;i++){var sole=soles.get(i).getAsJsonObject();soleBodies[i]=model.qualified(PolicySpec.text(sole,"body"));soleOffsets[i]=PolicySpec.numbers(sole.get("offset"),3);}
            }
        }
        return model;
    }
    @Override public void spawnAt(Vec3d feet,float yaw) {
        setPosition(feet.add(0,standingHeight(),0));spawnYaw=yaw;setBoundingBox(physicsBounds());
    }
    @Override public RefereeResettable referee(){return this;}
    @Override public void refereeReset(Vec3d feet,float yaw) {
        if(getWorld().isClient)throw new IllegalStateException("Referee placement belongs to the server");
        refereeFeet=feet;refereeYaw=yaw;
    }
    @Override public Box physicsBounds() {
        double radius=definition.number("width")/2;
        return bounds!=null?bounds:new Box(getX()-radius,getY()-standingHeight()-.1,getZ()-radius,
            getX()+radius,getY()-standingHeight()+definition.number("height")+.1,getZ()+radius);
    }
    @Override public void initialize(PhysicsBackend physics,Vec3d origin) {
        anchor=origin;model();
        try {
            for(var joint:physics.jointLayout(jointNames))
                PolicySpec.check(joint.qposDimension()==1&&joint.qvelDimension()==1,"policy joints must be scalar");
            layoutValid=true;
        }catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError error){layoutValid=false;fail(error);}
        if(failure==null)try{
            inference=inferenceLoader==null?PolicyInference.load(pack):inferenceLoader.get();
            if(cyclic!=null){ballInference=spec.ballNetwork()==null?null:PolicyInference.load(pack,true);cyclic.initialize(inference,ballInference);}
            if(spec.capabilities.recovery()) {
                recovery=new BoosterRecoveryController(BoosterRecoveryPolicy.load(spec,name->{
                    try(var stream=pack.resource(name)){return stream.readAllBytes();}
                    catch(java.io.IOException error){throw new IllegalStateException(error);}
                }));
                if(savedRecovery!=null){recovery.restore(savedRecovery);savedRecovery=null;}
            }
        }
        catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError error){fail(error);}
        try {
            if(savedNative.length>0){physics.restore(savedNative);rootState=physics.state(model.qualified(spec.rootBody));}
            else {
                if(layoutValid)physics.jointPositions(jointNames,spec.defaults);
                double yaw=Math.toRadians(-spawnYaw-90),c=Math.cos(yaw/2),s=Math.sin(yaw/2);
                double[] p=spec.initialPose;
                rootState[3]=c*p[3]-s*p[6];rootState[4]=c*p[4]-s*p[5];
                rootState[5]=c*p[5]+s*p[4];rootState[6]=c*p[6]+s*p[3];
            }
            double[] p=Frames.toMujoco(getX()-origin.x,getY()-origin.y,getZ()-origin.z);
            System.arraycopy(p,0,rootState,0,3);physics.setState(model.qualified(spec.rootBody),rootState);
        }catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError error) {
            savedNative=new byte[0];fail(error);
        }
    }
    @Override public void afterRebuild(PhysicsBackend physics,Vec3d origin){anchor=origin;}
    @Override public void beforeStep(PhysicsBackend physics,long step) {
        try {stepPolicy(physics,step);}
        catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError error) {
            fail(error);
            // Inference/action failures leave the current native state intact.
            try {if(layoutValid)applyTargets(physics,physics.jointPositions(jointNames),physics.jointVelocities(jointNames));}
            catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
            catch(RuntimeException|LinkageError invalidLayout){layoutValid=false;}
            physicsSteps++;
        }
    }
    private void stepPolicy(PhysicsBackend physics,long step) {
        if(refereeFeet!=null) {
            long previousPolicy=policySteps(),previousBall=ballSkillPolicySteps();
            stopBallSkill();resetLocomotion();
            if(recovery!=null)recovery.reset();
            priorPolicySteps=previousPolicy-externalInferences-(recovery==null?0:recovery.status().policySteps());
            if(externalSkill==null)priorBallSkillSteps=previousBall;
            double[] p=Frames.toMujoco(refereeFeet.x-anchor.x,refereeFeet.y+standingHeight()-anchor.y,refereeFeet.z-anchor.z);
            rootState=new double[13];System.arraycopy(p,0,rootState,0,3);
            double angle=Math.toRadians(-refereeYaw-90),c=Math.cos(angle/2),s=Math.sin(angle/2);double[] home=spec.initialPose;
            rootState[3]=c*home[3]-s*home[6];rootState[4]=c*home[4]-s*home[5];
            rootState[5]=c*home[5]+s*home[4];rootState[6]=c*home[6]+s*home[3];
            physics.setState(model.qualified(spec.rootBody),rootState);
            physics.jointPositions(jointNames,spec.defaults);physics.jointVelocities(jointNames,new double[spec.joints.length]);
            targetBall=null;savedNative=new byte[0];bounds=null;spawnYaw=refereeYaw;refereeFeet=null;
        }
        rootState=physics.state(model.qualified(spec.rootBody));
        if(!layoutValid){physicsSteps++;return;}
        double[] q=physics.jointPositions(jointNames),dq=physics.jointVelocities(jointNames);
        clampCommand();
        var context=observationBuilder.context(rootState,q,dq,lastAction,command);
        proprioception=new RobotProprioception(context.angularVelocity(),context.gravity(),q,dq,command);
        if(recovery!=null&&failure==null) {
            recovery.observe(Arrays.copyOfRange(rootState,3,7),Arrays.copyOfRange(rootState,10,13));
            if(controlSource==null&&recovery.status().available()&&getWorld() instanceof ServerWorld server
                    &&server.getGameRules().getBoolean(dev.mujobots.MujoBots.AUTO_GET_UP))recovery.request();
            if(recovery.consumeHandoff())resetAfterRecovery();
            if(recovery.status().ownsBody()){stopBallSkill();Arrays.fill(command,0);targetBall=null;}
        }
        if(cyclic!=null&&cyclic.countdown()==0)captureSoles(physics);
        if(step%5==0)poses.capture(captureFrame(rootState,physics.bodyPoses(bodyNames),anchor,step));
        if(controlSource!=null)controlSource.beforeStep(new RobotControlContext(
            observeBody(rootState,anchor,step,physics.time(),0,0,context.angularVelocity()[2],proprioception),
            id->{
                if(!(getWorld() instanceof ServerWorld world)||!(world.getEntity(id) instanceof dev.mujobots.entity.FootballBallEntity ball))return null;
                double[] state=physics.state(ball.bodyName());
                double[] position=Frames.toMinecraft(state[0],state[1],state[2]),velocity=Frames.toMinecraft(state[7],state[8],state[9]);
                return new BallObservation(id,new Vec3d(position[0]+anchor.x,position[1]+anchor.y,position[2]+anchor.z),new Vec3d(velocity[0],velocity[1],velocity[2]));
            },v->walk(v[0],v[1],v[2]),v->{},(id,heading,speed)->
                requestFootball(new FootballRequest(FootballAction.SHOOT,id,heading,speed,0)),
                this::requestRecovery,this::requestFootball));
        if(!RobotCommandRules.motionAllowed(getUuid())||shooting&&!RobotCommandRules.ballTaskAllowed(getUuid())){stopBallSkill();Arrays.fill(command,0);}
        if(recoveryOwnsBody()) {
            physics.controls(actuatorNames,recovery.substep(q,dq,Arrays.copyOfRange(rootState,3,7),Arrays.copyOfRange(rootState,10,13)));
            if(recovery.controlStep())RobotRecordings.capture(this,physics,step);
            if(controlSource!=null)controlSource.controlsApplied(step);
            physicsSteps++;return;
        }
        if(shooting&&externalSkill!=null&&externalSkill.finished()) {
            UUID completed=targetBall;FootballAction action=targetAction;
            stopBallSkill();completedBall=completed;completedAction=action;
        }
        if(cyclic!=null) {
            stepCyclic(physics,step,q,dq);
            if(controlSource!=null)controlSource.controlsApplied(step);
            physicsSteps++;return;
        }
        if(shooting&&externalSkill!=null&&failure==null) {
            updateBall(physics);
            long previous=externalSkill.policySteps();
            double[] torque=externalSkill.substep(q,dq,Arrays.copyOfRange(rootState,3,7),Arrays.copyOfRange(rootState,10,13));
            PolicySpec.check(torque.length==spec.joints.length,"football torque width");
            for(int i=0;i<torque.length;i++) {
                PolicySpec.check(Double.isFinite(torque[i]),"non-finite football torque");
                torque[i]=Math.clamp(torque[i],-spec.effort[i],spec.effort[i]);
            }
            long count=externalSkill.policySteps()-previous;
            PolicySpec.check(count>=0,"football inference counter moved backwards");
            externalInferences+=count;
            targets=skillTargets();countdown=skillCountdown();
            physics.controls(actuatorNames,torque);
            if(count>0)RobotRecordings.capture(this,physics,step);
            if(controlSource!=null)controlSource.controlsApplied(step);
            physicsSteps++;return;
        }
        boolean controlStep=failure==null&&countdown==0;
        if(controlStep) {
            float[] previous=lastAction.clone();
            float[] observation=observationBuilder.build(observationBuilder.context(rootState,q,dq,lastAction,command));
            transform(inference.infer(observation));policySteps++;countdown=spec.period;
            if(observer!=null)observer.accept(new Sample(step,physics.time(),rootState.clone(),q.clone(),dq.clone(),previous,
                command.clone(),observation,lastAction.clone(),targets.clone(),new double[]{anchor.x,anchor.y,anchor.z},null,null,0,false));
        }
        if(failure==null)countdown--;
        applyTargets(physics,q,dq);
        if(controlStep)RobotRecordings.capture(this,physics,step);
        if(controlSource!=null)controlSource.controlsApplied(step);
        physicsSteps++;
    }
    private void captureSoles(PhysicsBackend physics) {
        double[] poses=physics.bodyPoses(soleBodies);double[][] points=new double[2][];
        for(int i=0;i<2;i++) {
            int o=i*7;double[] rotated=PolicyObservation.inverse(new double[]{poses[o+3],-poses[o+4],-poses[o+5],-poses[o+6]},soleOffsets[i],false);
            points[i]=new double[]{poses[o]+rotated[0],poses[o+1]+rotated[1],poses[o+2]+rotated[2]};
        }
        for(int i=0;i<3;i++)soleMidpoint[i]=(points[0][i]+points[1][i])*.5;
        if(cyclic!=null)cyclic.supportDifference(points[0][2]-points[1][2]);
    }
    private void updateBall(PhysicsBackend physics) {
        if(targetBall==null||ballSkill()==null)return;
        var skill=ballSkill();
        if(!(getWorld() instanceof ServerWorld world)||!(world.getEntity(targetBall) instanceof dev.mujobots.entity.FootballBallEntity ball)) {
            skill.command(0,0,false,0,targetSpeed,targetFoot);return;
        }
        if(shooting){ball.observeFeet(this);ball.sampleFootContacts(physics);}
        double[] b=physics.state(ball.bodyName());
        if(cyclic==null&&soleBodies!=null)captureSoles(physics);
        double yaw=Math.atan2(2*(rootState[3]*rootState[6]+rootState[4]*rootState[5]),1-2*(rootState[5]*rootState[5]+rootState[6]*rootState[6]));
        double c=Math.cos(yaw),s=Math.sin(yaw),dx=b[0]-rootState[0],dy=b[1]-rootState[1],sx=soleMidpoint[0]-rootState[0],sy=soleMidpoint[1]-rootState[1];
        if(soleBodies!=null)skill.ballKinematics(c*b[7]+s*b[8],-s*b[7]+c*b[8],c*sx+s*sy,-s*sx+c*sy);
        skill.command(c*dx+s*dy,-s*dx+c*dy,true,Math.atan2(Math.sin(targetHeading-yaw),Math.cos(targetHeading-yaw)),targetSpeed,targetFoot);
    }
    private void stepCyclic(PhysicsBackend physics,long step,double[] q,double[] dq) {
        updateBall(physics);
        double[] effectiveCommand=shooting&&externalSkill==null?cyclic.approachCommand():command;
        effectiveCommand=RobotSpeedLimits.Envelope.of(capabilities()).clamp(effectiveCommand[0],effectiveCommand[1],effectiveCommand[2]);
        cyclic.walk(effectiveCommand);
        double[] orientation=Arrays.copyOfRange(rootState,3,7),gyro=Arrays.copyOfRange(rootState,10,13);
        long previous=policySteps();float[] prior=cyclic.lastOutput();
        double[] torque;
        if(failure!=null){applyTargets(physics,q,dq);return;}
        if(shooting&&externalSkill!=null) {
            cyclic.observeInactive(q,dq,orientation,gyro,externalSkill.targets(),externalSkill.countdown());
            long count=externalSkill.policySteps();torque=externalSkill.substep(q,dq,orientation,gyro);externalInferences+=externalSkill.policySteps()-count;
            cyclic.resume(new BallSkill.Handoff(externalSkill.countdown(),externalSkill.targets()));
        } else torque=cyclic.substep(q,dq,orientation,gyro);
        physics.controls(actuatorNames,torque);
        if(policySteps()!=previous) {
            targets=cyclic.targets();lastAction=cyclic.lastOutput();
            if(observer!=null&&!(shooting&&externalSkill!=null))observer.accept(new Sample(step,physics.time(),rootState.clone(),q.clone(),dq.clone(),prior,
                effectiveCommand.clone(),cyclic.lastObservation(),cyclic.lastOutput(),targets.clone(),new double[]{anchor.x,anchor.y,anchor.z},cyclic.lastCheckpoint(),cyclic.lastBall(),
                ((Number)cyclic.lastCheckpoint().getOrDefault("sole_height_difference",0)).doubleValue(),cyclic.kicking()));
            RobotRecordings.capture(this,physics,step);
        }
    }
    private void applyTargets(PhysicsBackend physics,double[] q,double[] dq) {
        double[] controls=targets.clone();
        if(!spec.positionActuation)for(int i=0;i<controls.length;i++) {
            if(spec.floatState)controls[i]=Math.clamp((float)((float)((float)spec.kp[i]*((float)targets[i]-(float)q[i]))
                -(float)((float)spec.kd[i]*(float)dq[i])),-spec.effort[i],spec.effort[i]);
            else controls[i]=Math.clamp(spec.kp[i]*(targets[i]-q[i])-spec.kd[i]*dq[i],-spec.effort[i],spec.effort[i]);
        }
        physics.controls(actuatorNames,controls);
    }
    private void fail(Throwable error) {
        if(failure!=null)return;
        failure="Policy "+spec.id+" failed: "+error;
        if(recovery!=null)recovery.fail(failure);
        stopBallSkill();
        resetLocomotion();
        dev.mujobots.MujoBots.LOGGER.error("{}; holding default targets and releasing control",failure,error);
        try{releaseControl(failure);}
        catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError releaseFailure){dev.mujobots.MujoBots.LOGGER.error("Failed policy control-release callback",releaseFailure);}
    }
    private void transform(float[] raw) {
        PolicySpec.check(raw.length==lastAction.length,"action width");
        double[] desired=spec.defaults.clone();
        if(spec.floatAction)for(int i=0;i<desired.length;i++)desired[i]=(float)desired[i];
        for(int i=0;i<raw.length;i++) {
            PolicySpec.check(Float.isFinite(raw[i]),"non-finite policy action");
            lastAction[i]=(float)Math.clamp(raw[i],actionClip[0],actionClip[1]);
            float scaled=(lastAction[i]+(float)spec.bias[i])*(float)spec.scale[i];
            desired[spec.actionIndices[i]]=spec.floatAction?(float)(scaled+(float)spec.offset[i]):scaled+spec.offset[i];
            PolicySpec.check(Double.isFinite(desired[spec.actionIndices[i]]),"non-finite policy target");
        }
        for(int i=0;i<targets.length;i++) {
            targets[i]=spec.floatAction?
                (float)((float)targets[i]+(float)((float)actionFilter*((float)desired[i]-(float)targets[i]))):
                targets[i]+actionFilter*(desired[i]-targets[i]);
            PolicySpec.check(Double.isFinite(targets[i]),"non-finite filtered policy target");
        }
    }
    @Override public void afterTick(PhysicsBackend physics,Vec3d origin) {
        try {finishTick(physics,origin);}
        catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError error){fail(error);}
    }
    private void finishTick(PhysicsBackend physics,Vec3d origin) {
        anchor=origin;long step=finishBodyTick(physics,origin,.15);
        if(!layoutValid)return;
        double[] q=physics.jointPositions(jointNames),dq=physics.jointVelocities(jointNames);
        var context=observationBuilder.context(rootState,q,dq,lastAction,command);
        proprioception=new RobotProprioception(context.angularVelocity(),context.gravity(),q,dq,command);
        if(controlSource!=null)controlSource.afterTick(observeBody(rootState,origin,step,physics.time(),0,0,context.angularVelocity()[2],proprioception));
        entity.velocityDirty=true;
    }
    @Override public RobotCapabilities capabilities(){return RobotSpeedLimits.apply(definition,capabilities);}
    @Override public FootballCapabilities footballCapabilities(){return footballCapabilities;}
    @Override public boolean requestFootball(FootballRequest request) {
        if(failure!=null||recoveryOwnsBody()||ballSkill()==null||!footballCapabilities.supports(request.action())
                ||!RobotCommandRules.motionAllowed(getUuid())||!RobotCommandRules.ballTaskAllowed(getUuid())
                ||!(getWorld() instanceof ServerWorld world)
                ||!(world.getEntity(request.ball()) instanceof dev.mujobots.entity.FootballBallEntity ball)
                ||ball.isRemoved()||ball.squaredDistanceTo(entity)>48*48||!ballSkill().accepts(request))return false;
        if(request.ball().equals(completedBall)&&request.action()==completedAction)return true;
        completedBall=null;completedAction=null;
        if(!startFootballAction(request.action()))return false;
        targetBall=request.ball();targetHeading=request.worldHeading();targetFoot=request.preferredFoot();
        targetSpeed=footballCapabilities.actions().get(request.action()).clamp(request.speed());
        return true;
    }
    @Override public RobotRecoveryStatus recoveryStatus(){if(recovery!=null&&failure==null)return recovery.status();return new RobotRecoveryStatus(failure==null?RobotRecoveryStatus.State.READY:RobotRecoveryStatus.State.FAILED,
        false,false,"",0,failure==null?(spec.capabilities.recovery()?"Recovery status is server-owned; awaiting native initialization":"Recovery is not supplied by this policy"):failure);}
    @Override public boolean requestRecovery(){return failure==null&&recovery!=null&&!getWorld().isClient&&recovery.request();}
    private boolean recoveryOwnsBody(){return failure==null&&recovery!=null&&recovery.status().ownsBody();}
    private void resetAfterRecovery() {
        long walkSteps=policySteps()-(recovery==null?0:recovery.status().policySteps()),ballSteps=ballSkillPolicySteps();
        stopBallSkill();resetLocomotion();targetBall=null;
        priorPolicySteps=walkSteps-externalInferences;
        if(externalSkill==null)priorBallSkillSteps=ballSteps;
    }
    @Override public RobotControlSource controlSource(){return controlSource;}
    @Override public boolean claimControl(RobotControlSource source) {
        if(failure!=null||source==null||controlSource!=null)return false;stopBallSkill();Arrays.fill(command,0);controlSource=source;return true;
    }
    @Override public void releaseControl(String reason) {
        stopBallSkill();
        RobotControlSource previous=controlSource;controlSource=null;
        if(previous!=null){Arrays.fill(command,0);previous.released(reason);}
    }
    @Override public RobotObservation observation() {
        long step=getWorld() instanceof ServerWorld world?PhysicsWorld.get(world).substeps():0;
        return observeBody(rootState,anchor,step,step*.002,0,0,
            proprioception==null?observationBuilder.context(rootState,spec.defaults,new double[spec.joints.length],lastAction,command).angularVelocity()[2]:
                proprioception.bodyGyro()[2],proprioception);
    }
    @Override public void walk(double forward,double left,double yaw) {
        if(failure!=null||recoveryOwnsBody())return;
        stopBallSkill();
        double[] values=RobotSpeedLimits.Envelope.of(capabilities()).clamp(forward,left,yaw);
        System.arraycopy(values,0,command,0,3);
    }
    @Override public double[] walkCommand(){return command.clone();}
    @Override public void stopMotion(){stopBallSkill();Arrays.fill(command,0);}
    @Override public BallSkill ballSkill(){return externalSkill!=null?externalSkill:embeddedBallAllowed&&spec.ballNetwork()!=null?cyclic:null;}
    @Override public void startBallSkill(){startFootballAction(FootballAction.SHOOT);}
    private boolean startFootballAction(FootballAction action) {
        if(failure!=null||recoveryOwnsBody()||ballSkill()==null||!footballCapabilities.supports(action))return false;
        if(shooting&&targetAction==action)return true;
        if(shooting)stopBallSkill();
        if(!ballSkill().select(action))return false;
        Arrays.fill(command,0);ballSkill().begin(new BallSkill.Handoff(controlCountdown(),controlTargets()));
        targetAction=action;shooting=true;return true;
    }
    private double[] skillTargets() {
        double[] next=externalSkill.targets();
        PolicySpec.check(next.length==spec.joints.length,"football target width");
        for(double value:next)PolicySpec.check(Double.isFinite(value),"non-finite football target");
        return next.clone();
    }
    private int skillCountdown() {
        int next=externalSkill.countdown();
        PolicySpec.check(next>=0&&next<spec.period,"football handoff countdown must fit the selected WALK cadence");
        return next;
    }
    @Override public void stopBallSkill(){
        completedBall=null;completedAction=null;
        if(!shooting)return;
        shooting=false;
        targetBall=null;
        try{ballSkill().stop();}
        catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError error){dev.mujobots.MujoBots.LOGGER.error("Failed ball-skill stop callback",error);}
        if(externalSkill!=null&&cyclic!=null) {
            try{cyclic.resume(new BallSkill.Handoff(externalSkill.countdown(),externalSkill.targets()));}
            catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
        catch(RuntimeException|LinkageError error){dev.mujobots.MujoBots.LOGGER.error("Failed ball-skill handoff callback",error);}
        }
        if(externalSkill!=null&&cyclic==null) {
            try {
                targets=skillTargets();countdown=skillCountdown();
                lastAction=new float[spec.actionJoints.length];observationBuilder=new PolicyObservation(spec);
            }catch(dev.mujocraft.physics.NativePhysicsException nativeFailure){throw nativeFailure;}
            catch(RuntimeException|LinkageError error){targets=spec.defaults.clone();countdown=0;dev.mujobots.MujoBots.LOGGER.error("Failed football handoff",error);}
        }
    }
    @Override public boolean ballSkillActive(){return shooting;}
    @Override public long ballSkillPolicySteps(){return priorBallSkillSteps+(ballSkill()==null?0:ballSkill().policySteps());}
    @Override public long policySteps(){return priorPolicySteps+(cyclic==null?policySteps:cyclic.totalPolicySteps())+externalInferences+(recovery==null?0:recovery.status().policySteps());}
    @Override public double standingHeight(){return spec.initialPose[2];}
    @Override public String rootBody(){return spec.rootBody;}
    @Override public String viewBody(){return spec.data.has("view")?PolicySpec.text(spec.data.getAsJsonObject("view"),"body"):rootBody();}
    @Override public double[] viewOffset(){return spec.data.has("view")?PolicySpec.numbers(spec.data.getAsJsonObject("view").get("offset"),3):new double[3];}
    @Override public List<String> footBodies(){return Arrays.stream(PolicySpec.stringsOrEmpty(spec.data,"feet")).map(model()::qualified).toList();}
    @Override public double impulseMass(){return spec.data.get("mass").getAsDouble();}
    @Override public RecordingLayout recordingLayout(){return new RecordingLayout(spec.data,spec.joints.clone(),spec.bodies.clone(),1/spec.data.get("control_dt").getAsDouble());}
    @Override public String recordingPolicy(){return recoveryOwnsBody()?"POLICY_"+spec.id+"_RECOVERY_"+recovery.status().state()+"_"+recovery.status().variant():shooting&&externalSkill!=null?externalSkill.modeLabel():cyclic==null?"POLICY_"+spec.id:cyclic.modeLabel();}
    @Override public double[] lastPolicyAction() {
        if(recoveryOwnsBody())return recovery.lastAction();
        if(shooting&&externalSkill!=null)return externalSkill.lastAction();
        if(cyclic!=null)return shooting&&externalSkill!=null?externalSkill.lastAction():cyclic.lastAction();
        double[] values=new double[spec.joints.length];
        for(int i=0;i<lastAction.length;i++)values[spec.actionIndices[i]]=lastAction[i];return values;
    }
    @Override public LocomotionHandoff handoff(){return this;}
    @Override public int controlCountdown(){return cyclic==null?countdown:cyclic.countdown();}
    @Override public double[] controlTargets(){return cyclic==null?targets.clone():cyclic.targets();}
    private static NbtList values(double[] values){var list=new NbtList();for(double value:values)list.add(NbtDouble.of(value));return list;}
    private static double[] read(NbtCompound nbt,String key,int size) {
        var list=nbt.getList(key,NbtElement.DOUBLE_TYPE);PolicySpec.check(list.size()==size,"saved "+key+" width");
        double[] values=new double[size];for(int i=0;i<size;i++){values[i]=list.getDouble(i);PolicySpec.check(Double.isFinite(values[i]),"saved finite "+key);}return values;
    }
    @Override public NbtCompound locomotionState() {
        if(cyclic!=null){var state=new NbtCompound();state.putString("policyContract",policyContract);state.put("cyclic",cyclic.save());state.put("command",values(command));return state;}
        var nbt=new NbtCompound();nbt.putString("policyContract",policyContract);nbt.put("command",values(command));nbt.put("targets",values(targets));
        double[] last=new double[lastAction.length];for(int i=0;i<last.length;i++)last[i]=lastAction[i];
        nbt.put("lastAction",values(last));nbt.putInt("countdown",countdown);nbt.putLong("policySteps",policySteps);
        nbt.put("observation",observationBuilder.save());return nbt;
    }
    @Override public void restoreLocomotion(NbtCompound nbt) {
        try {readLocomotion(nbt);}
        catch(RuntimeException error) {
            resetLocomotion();
            if(!restoreWarning) {
                restoreWarning=true;
                dev.mujobots.MujoBots.LOGGER.warn("Reset incompatible saved policy history/locomotion for {}: {}",spec.id,error.toString());
            }
        }
    }
    private void readLocomotion(NbtCompound nbt) {
        PolicySpec.check(!nbt.contains("policyContract")||nbt.getString("policyContract").equals(policyContract),"saved gait/policy contract changed");
        if(cyclic!=null) {
            PolicySpec.check(nbt.contains("cyclic"),"saved cyclic policy state");cyclic.restore(nbt.getCompound("cyclic"));
            System.arraycopy(read(nbt,"command",3),0,command,0,3);validateCommand();targets=cyclic.targets();lastAction=cyclic.lastOutput();return;
        }
        System.arraycopy(read(nbt,"command",3),0,command,0,3);targets=read(nbt,"targets",spec.joints.length);
        validateCommand();
        double[] last=read(nbt,"lastAction",spec.actionJoints.length);
        for(int i=0;i<last.length;i++) {
            lastAction[i]=(float)last[i];PolicySpec.check(Float.isFinite(lastAction[i]),"saved finite float action");
        }
        countdown=nbt.getInt("countdown");PolicySpec.check(countdown>=0&&countdown<spec.period,"saved countdown");
        policySteps=nbt.getLong("policySteps");PolicySpec.check(policySteps>=0,"saved policySteps");
        observationBuilder=new PolicyObservation(spec);observationBuilder.restore(nbt.getCompound("observation"));
    }
    private void validateCommand() {
        double[] values=RobotSpeedLimits.Envelope.of(capabilities()).clamp(command[0],command[1],command[2]);
        PolicySpec.check(Arrays.equals(values,command),"saved command outside current envelope");
    }
    private void clampCommand() {
        double[] values=RobotSpeedLimits.Envelope.of(capabilities()).clamp(command[0],command[1],command[2]);
        System.arraycopy(values,0,command,0,3);
    }
    @Override public void save(NbtCompound nbt){
        saveBody(nbt);nbt.put("controller",locomotionState());if(failure!=null)nbt.putString("policyFailure",failure);
        nbt.putBoolean("ballSkillActive",shooting);nbt.putLong("externalInferences",externalInferences);
        nbt.putLong("priorPolicySteps",priorPolicySteps);nbt.putLong("priorBallSkillSteps",priorBallSkillSteps);
        if(recovery!=null)nbt.put("recovery",recovery.save());else if(savedRecovery!=null)nbt.put("recovery",savedRecovery.copy());
        if(refereeFeet!=null){nbt.putDouble("refereeX",refereeFeet.x);nbt.putDouble("refereeY",refereeFeet.y);nbt.putDouble("refereeZ",refereeFeet.z);nbt.putFloat("refereeYaw",refereeYaw);}
        if(externalSkill!=null){nbt.put("ballSkill",externalSkill.save());nbt.putString("ballSkillProvider",externalProviderId);}
        else if(savedBallSkill!=null){nbt.put("ballSkill",savedBallSkill.copy());nbt.putString("ballSkillProvider",savedBallProvider);}
        if(externalSkill!=null&&savedBallSkill!=null) {
            nbt.put("unavailableBallSkill",savedBallSkill.copy());nbt.putString("unavailableBallProvider",savedBallProvider);
        }
        if(targetBall!=null){nbt.putUuid("targetBall",targetBall);nbt.putDouble("targetHeading",targetHeading);nbt.putDouble("targetSpeed",targetSpeed);nbt.putString("footballAction",targetAction.name());nbt.putInt("footballFoot",targetFoot);}
        if(completedBall!=null){nbt.putUuid("completedFootballBall",completedBall);nbt.putString("completedFootballAction",completedAction.name());}
    }
    @Override public void restore(NbtCompound nbt) {
        restoreBody(nbt);if(nbt.contains("controller"))restoreLocomotion(nbt.getCompound("controller"));
        boolean gaitMatches=!nbt.getCompound("controller").contains("policyContract")||
            nbt.getCompound("controller").getString("policyContract").equals(policyContract);
        boolean providerMatches=gaitMatches&&(!nbt.contains("ballSkillProvider")?externalProviderId.equals("default"):
            externalProviderId.equals(nbt.getString("ballSkillProvider")));
        if(nbt.contains("unavailableBallSkill")) {
            savedBallSkill=nbt.getCompound("unavailableBallSkill").copy();savedBallProvider=nbt.getString("unavailableBallProvider");
        }
        if(nbt.contains("ballSkill")) {
            if(externalSkill!=null&&providerMatches)try{externalSkill.restore(nbt.getCompound("ballSkill"));}
            catch(RuntimeException error){fail(error);}
            else {savedBallSkill=nbt.getCompound("ballSkill").copy();savedBallProvider=nbt.getString("ballSkillProvider");}
        }
        shooting=failure==null&&gaitMatches&&ballSkill()!=null&&(externalSkill==null||providerMatches)&&nbt.getBoolean("ballSkillActive");externalInferences=nbt.getLong("externalInferences");
        completedBall=null;completedAction=null;
        if(!shooting&&gaitMatches&&providerMatches&&nbt.containsUuid("completedFootballBall"))try {
            var action=FootballAction.valueOf(nbt.getString("completedFootballAction"));
            if(footballCapabilities.supports(action)){completedBall=nbt.getUuid("completedFootballBall");completedAction=action;}
        }catch(IllegalArgumentException ignored){}
        priorPolicySteps=nbt.getLong("priorPolicySteps");priorBallSkillSteps=nbt.getLong("priorBallSkillSteps");
        if(spec.capabilities.recovery()&&nbt.contains("recovery")) {
            if(recovery!=null)try{recovery.restore(nbt.getCompound("recovery"));}
            catch(RuntimeException error){fail(error);}
            else savedRecovery=nbt.getCompound("recovery").copy();
        }
        if(nbt.contains("refereeX")){refereeFeet=new Vec3d(nbt.getDouble("refereeX"),nbt.getDouble("refereeY"),nbt.getDouble("refereeZ"));refereeYaw=nbt.getFloat("refereeYaw");}
        if(nbt.containsUuid("targetBall")) {
            try {
                var request=new FootballRequest(nbt.contains("footballAction")?FootballAction.valueOf(nbt.getString("footballAction")):FootballAction.SHOOT,
                    nbt.getUuid("targetBall"),nbt.getDouble("targetHeading"),nbt.getDouble("targetSpeed"),nbt.getInt("footballFoot"));
                PolicySpec.check(footballCapabilities.supports(request.action()),"saved football action unavailable");
                if(shooting) {
                    targetAction=request.action();targetBall=request.ball();targetHeading=request.worldHeading();targetFoot=request.preferredFoot();
                    targetSpeed=footballCapabilities.actions().get(targetAction).clamp(request.speed());
                    if(!ballSkill().select(targetAction))stopBallSkill();
                }
            }catch(IllegalArgumentException error){stopBallSkill();}
        }
        if(nbt.contains("policyFailure",NbtElement.STRING_TYPE)) {failure=nbt.getString("policyFailure");resetLocomotion();}
        if(nbt.getBoolean("externalControlled")){stopBallSkill();Arrays.fill(command,0);}
    }
}
