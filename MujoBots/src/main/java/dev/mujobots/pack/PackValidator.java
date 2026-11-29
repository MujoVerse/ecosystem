package dev.mujobots.pack;

import com.google.gson.*;
import java.io.IOException;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Format-1 runtime contract, mirrored by minepilot.packs (CI adds legal/hash review). */
public final class PackValidator {
    public static final String ASSETS="assets/mujobots/";
    public record Entry(String id,String kind,String root) {}
    public record Validated(String id,List<Entry> robots,List<Entry> exhibits) {}
    private PackValidator() {}
    private static void check(boolean valid,String rule,String detail) {
        if(!valid)throw new IllegalArgumentException(rule+": "+detail);
    }
    public static String path(String value) {
        check(value!=null&&!value.isEmpty()&&!value.startsWith("/")&&!value.contains("\\"),"schema","unsafe path "+value);
        String stripped=value.endsWith("/")?value.substring(0,value.length()-1):value;
        for(String part:stripped.split("/",-1))check(!part.isEmpty()&&!part.equals(".")&&!part.equals(".."),"schema","unsafe path "+value);
        return value;
    }
    public static boolean matches(String name,String glob) {
        path(glob);StringBuilder regex=new StringBuilder();
        for(int i=0;i<glob.length();i++) {
            char c=glob.charAt(i);
            if(c=='*') {if(i+1<glob.length()&&glob.charAt(i+1)=='*'){regex.append(".*");i++;}else regex.append("[^/]*");}
            else if(c=='?')regex.append("[^/]");else regex.append(Pattern.quote(String.valueOf(c)));
        }
        return name.matches(regex.toString());
    }
    private static String string(JsonObject obj,String key) {
        JsonElement value=obj.get(key);
        check(value!=null&&value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString()&&!value.getAsString().isEmpty(),"schema","missing string "+key);
        return value.getAsString();
    }
    private static JsonArray array(JsonObject obj,String key) {
        check(obj.has(key)&&obj.get(key).isJsonArray(),"schema","missing array "+key);return obj.getAsJsonArray(key);
    }
    private static JsonObject json(Path root,String name)throws IOException {
        try{return JsonParser.parseString(Files.readString(root.resolve(path(name)))).getAsJsonObject();}
        catch(RuntimeException error){throw new IllegalArgumentException("schema: invalid JSON "+name,error);}
    }
    public static Validated validate(Path root,String pointer,Set<String> installed,Set<String> packs)throws IOException {
        check(pointer.startsWith(ASSETS+"packs/")&&pointer.endsWith(".json"),"schema","invalid pack pointer");
        JsonObject mod=json(root,"fabric.mod.json");
        check(mod.has("schemaVersion")&&mod.get("schemaVersion").getAsInt()==1,"schema","invalid Fabric metadata");
        string(mod,"id");check(mod.has("depends")&&mod.get("depends").isJsonObject(),"schema","missing dependencies");
        string(mod.getAsJsonObject("depends"),"mujobots");
        check(mod.has("custom")&&mod.getAsJsonObject("custom").has("mujobots:pack")&&string(mod.getAsJsonObject("custom"),"mujobots:pack").equals(pointer),"schema","invalid pack pointer");
        JsonObject m=json(root,pointer);
        check(m.has("format")&&m.get("format").isJsonPrimitive()&&m.getAsJsonPrimitive("format").isNumber()&&m.get("format").getAsString().equals("1"),"schema","unsupported format");
        String id=string(m,"id");check(id.matches("[a-z][a-z0-9_]*"),"schema","invalid pack id");string(m,"version");
        check(m.has("name")&&m.get("name").isJsonObject(),"schema","missing name");string(m.getAsJsonObject("name"),"en");
        check(!packs.contains(id),"uniqueness","duplicate pack id "+id);
        Set<String> names=new HashSet<>();
        try(var walk=Files.walk(root.resolve("assets/mujobots"))) {
            for(Path p:walk.filter(Files::isRegularFile).toList()) {
                check(p.toRealPath().startsWith(root.toRealPath()),"schema","symlink escapes pack directory");
                names.add(root.relativize(p).toString().replace('\\','/'));
            }
        }
        Set<String> seen=new HashSet<>();List<Entry> robots=new ArrayList<>(),exhibits=new ArrayList<>();
        for(String key:List.of("robots","exhibits"))for(JsonElement element:array(m,key)) {
            JsonObject e=element.getAsJsonObject();String robot=string(e,"id"),kind=string(e,"kind"),assetRoot=path(string(e,"root"));
            check(robot.matches("[a-z][a-z0-9_]*"),"schema","invalid robot id");
            check(kind.equals("exhibit")||kind.equals("policy")||kind.matches("[a-z][a-z0-9_]*:[a-z][a-z0-9_]*"),"schema","invalid kind "+kind);
            check(assetRoot.endsWith("/")&&assetRoot.startsWith(key.equals("exhibits")?"exhibits/":"robots/"),"schema","invalid asset root");
            check(!kind.equals("exhibit")||assetRoot.equals("exhibits/"+robot+"/"),"schema","exhibit root must match id");
            check(key.equals("exhibits")==kind.equals("exhibit"),"schema","kind in wrong array");
            if(!kind.equals("exhibit"))check(assetRoot.equals("robots/"+robot+"/"),"schema","robot root must match id");
            check(seen.add(robot)&&!installed.contains(robot),"uniqueness","duplicate robot id "+robot);
            check(names.stream().anyMatch(n->n.startsWith(ASSETS+assetRoot)),"coverage","empty robot root "+assetRoot);
            Entry entry=new Entry(robot,kind,assetRoot);(key.equals("robots")?robots:exhibits).add(entry);
        }
        check(Files.isRegularFile(root.resolve("LICENSE"))&&!Files.readString(root.resolve("LICENSE")).isBlank(),"licence","missing pack LICENSE");
        JsonArray rules=array(m,"files");
        for(JsonElement r:rules) {
            JsonObject rule=r.getAsJsonObject();path(string(rule,"glob"));string(rule,"spdx");string(rule,"holder");
            Path notice=root.resolve(ASSETS+path(string(rule,"notice")));
            check(Files.isRegularFile(notice)&&!Files.readString(notice).isBlank(),"licence","missing notice "+notice);
        }
        for(String name:names) {
            long count=rules.asList().stream().filter(r->matches(name.substring(ASSETS.length()),r.getAsJsonObject().get("glob").getAsString())).count();
            check(count==1,"coverage",name+": "+count+" matching files entries (expected 1)");
        }
        JsonObject provenance=json(root,path(string(m,"provenance")));
        check(provenance.has("format")&&provenance.get("format").getAsInt()==1&&provenance.has("files")&&provenance.get("files").isJsonObject(),"provenance","invalid provenance");
        JsonArray sources=array(provenance,"sources");check(!sources.isEmpty(),"provenance","missing sources");
        for(JsonElement source:sources){JsonObject s=source.getAsJsonObject();string(s,"url");string(s,"revision");check(!array(s,"transformations").isEmpty(),"provenance","missing transformations");}
        for(Entry e:robots)validateRobot(root,e);
        for(Entry e:exhibits)validateExhibit(root,e);
        return new Validated(id,List.copyOf(robots),List.copyOf(exhibits));
    }
    private static void validateRobot(Path root,Entry entry)throws IOException {
        String prefix=ASSETS+entry.root();JsonObject robot=json(root,prefix+"robot.json");
        check(string(robot,"format").equals("mujobots-robot")&&robot.get("version").getAsInt()==1
            &&string(robot,"id").equals(entry.id())&&string(robot,"kind").equals(entry.kind()),"schema","robot.json identity/format mismatch");
        check(Files.isRegularFile(root.resolve(prefix+path(string(robot,"mjcf")))),"schema","missing MJCF");string(robot,"category");
        check(robot.has("name")&&robot.get("name").isJsonObject(),"schema","robot names");
        for(String key:List.of("width","height"))check(robot.has(key)&&Double.isFinite(robot.get(key).getAsDouble())&&robot.get(key).getAsDouble()>0,"schema","robot "+key);
        JsonObject capabilities=robot.getAsJsonObject("capabilities");
        for(var size:Map.of("walk",4,"head",4,"shotSpeed",2).entrySet()) {
            if(!size.getKey().equals("walk")&&!capabilities.has(size.getKey()))continue;
            JsonArray values=array(capabilities,size.getKey());check(values.size()==size.getValue(),"schema","capability "+size.getKey());
            for(var value:values)check(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isNumber()&&Double.isFinite(value.getAsDouble()),"schema","capability number");
        }
        for(String key:List.of("recovery","dribble"))check(capabilities.has(key)&&capabilities.get(key).isJsonPrimitive()&&capabilities.getAsJsonPrimitive(key).isBoolean(),"schema","capability "+key);
        var walk=capabilities.getAsJsonArray("walk");var head=capabilities.getAsJsonArray("head");var shot=capabilities.getAsJsonArray("shotSpeed");
        check(walk.get(0).getAsDouble()<=0&&walk.get(1).getAsDouble()>=0&&walk.get(2).getAsDouble()>=0&&walk.get(3).getAsDouble()>=0,
            "schema","walk envelope");
        check((head==null||head.get(0).getAsDouble()<=head.get(1).getAsDouble()&&head.get(2).getAsDouble()<=head.get(3).getAsDouble())
            &&(shot==null||shot.get(0).getAsDouble()<=shot.get(1).getAsDouble()),"schema","ordered capability ranges");
        check(robot.has("visual")&&robot.get("visual").isJsonObject(),"schema","live robot "+entry.id()+" requires visual data");
        JsonObject visual=robot.getAsJsonObject("visual");
        JsonObject manifest=json(root,prefix+path(string(visual,"file")));
        check(!manifest.has("materials")||manifest.get("materials").isJsonObject(),
            "schema","visual materials must be an object");
        JsonObject joints=robot.getAsJsonObject("joints");check(joints!=null,"schema","robot joints");
        JsonObject profile=json(root,prefix+path(string(joints,"profile")));array(profile,string(joints,"names"));
        check(robot.has("parameters")&&robot.get("parameters").isJsonObject(),"schema","controller parameters");
        LocalPackSupplement.validate(root,prefix,entry.id(),robot);
        if(robot.has("official_football")) {
            check((entry.id().equals("booster_k1")||entry.id().equals("booster_t1"))&&entry.kind().equals("policy"),"football","official football identity");
            var definition=new dev.mujobots.api.RobotDefinition(entry.id(),entry.kind(),"",entry.root(),robot);
            var official=dev.mujobots.api.RobotMotionProfiles.profiles(definition).stream().filter(p->p.id().equals("official")).findFirst().orElseThrow();
            check(official.footballProvider().equals("booster_official_"+entry.id().substring("booster_".length())),"football","official football binding");
            var declaration=robot.getAsJsonObject("official_football");
            String profilePath=path(string(declaration,"profile"));
            byte[] bytes=Files.readAllBytes(root.resolve(prefix+profilePath));
            check(dev.mujobots.controller.policy.BoosterRecoveryPolicy.sha256(bytes).equals(string(declaration,"sha256")),"football","profile hash");
            String parent=profilePath.substring(0,profilePath.lastIndexOf('/')+1);
            var selected=new dev.mujobots.controller.policy.PolicySpec(json(root,prefix+official.policy()));
            check(selected.data.has("gait")&&string(selected.data.getAsJsonObject("gait"),"provider").equals("booster-official")
                &&!selected.positionActuation,"football","official WALK/torque contract");
            java.util.function.Function<String,byte[]> read=name->{
                try{return Files.readAllBytes(root.resolve(prefix+parent+path(name)));}
                catch(IOException error){throw new IllegalArgumentException("Missing football resource "+name,error);}
            };
            if(entry.id().equals("booster_t1")) {
                var football=new dev.mujobots.controller.policy.T1FootballPolicy(json(root,prefix+profilePath),selected.joints,read);
                check(!declaration.has("fancy_kick")||declaration.get("fancy_kick").isJsonPrimitive()
                    &&declaration.getAsJsonPrimitive("fancy_kick").isBoolean(),"football","T1 boolean fancy declaration");
                check(football.hasFancy()==(declaration.has("fancy_kick")&&declaration.get("fancy_kick").getAsBoolean()),
                    "football","T1 fancy declaration/contract mismatch");
                check(!declaration.has("goalkeep")||declaration.get("goalkeep").isJsonPrimitive()
                    &&declaration.getAsJsonPrimitive("goalkeep").isBoolean(),"football","T1 boolean goalie declaration");
                check(football.hasGoalie()==(declaration.has("goalkeep")&&declaration.get("goalkeep").getAsBoolean()),
                    "football","T1 goalie declaration/contract mismatch");
                check(!declaration.has("short_pass")||declaration.get("short_pass").isJsonPrimitive()
                    &&declaration.getAsJsonPrimitive("short_pass").isBoolean(),"football","T1 boolean pass declaration");
                check(football.hasPass()==(declaration.has("short_pass")&&declaration.get("short_pass").getAsBoolean()),
                    "football","T1 pass declaration/contract mismatch");
                check(!declaration.has("fancy_forward")||declaration.get("fancy_forward").isJsonPrimitive()
                    &&declaration.getAsJsonPrimitive("fancy_forward").isBoolean(),"football","T1 boolean fancy-forward declaration");
                check(football.hasFancyForward()==(declaration.has("fancy_forward")&&declaration.get("fancy_forward").getAsBoolean()),
                    "football","T1 fancy-forward declaration/contract mismatch");
            }
            else new dev.mujobots.controller.policy.K1FootballPolicy(json(root,prefix+profilePath),selected.joints,read);
        }
        check(!robot.has("motion")||entry.kind().equals("policy"),"motion","profiles require the policy kind");
        if(entry.kind().equals("policy")) {
            String policyPath=path(string(robot,"policy"));
            var spec=new dev.mujobots.controller.policy.PolicySpec(json(root,prefix+policyPath));
            if(robot.has("sole_frames")) {
                var soles=array(robot,"sole_frames");check(soles.size()==2,"motion","two named sole frames");
                for(var sole:soles) {
                    var frame=sole.getAsJsonObject();
                    check(Arrays.asList(spec.bodies).contains(string(frame,"body")),"motion","unknown sole body");
                    dev.mujobots.controller.policy.PolicySpec.numbers(frame.get("offset"),3);
                }
            }
            var definition=new dev.mujobots.api.RobotDefinition(entry.id(),entry.kind(),"",entry.root(),robot);
            for(var motionProfile:dev.mujobots.api.RobotMotionProfiles.profiles(definition))if(!motionProfile.policy().equals(policyPath)) {
                var selected=dev.mujobots.api.RobotMotionProfiles.select(definition,motionProfile.id()).data();
                var alternate=new dev.mujobots.controller.policy.PolicySpec(json(root,prefix+motionProfile.policy()));
                for(String field:List.of("mjcf","model_files","joints","bodies","root_body","mass","feet"))
                    check(Objects.equals(spec.data.get(field),alternate.data.get(field)),"motion","profiles must share robot plant "+field);
                check(spec.actuation.get("actuators").equals(alternate.actuation.get("actuators"))&&spec.positionActuation==alternate.positionActuation,
                    "motion","profiles must share actuation mechanism");
                validatePolicyProfile(root,entry,selected);
            }
            check(spec.id.equals(entry.id())&&spec.mjcf.equals(string(robot,"mjcf")),"policy","identity/MJCF mismatch");
            check(string(joints,"profile").equals(policyPath)&&string(joints,"names").equals("joints"),"policy","joint profile must select policy joints");
            double[] expected={spec.capabilities.minimumForward(),spec.capabilities.maximumForward(),
                spec.capabilities.maximumLateral(),spec.capabilities.maximumYawRate()};
            for(int i=0;i<4;i++)check(walk.get(i).getAsDouble()==expected[i],"policy","capability command mismatch");
            check(capabilities.get("recovery").getAsBoolean()==spec.capabilities.recovery()&&!capabilities.get("dribble").getAsBoolean(),"policy","recovery/dribble contract mismatch");
            if(spec.capabilities.recovery())dev.mujobots.controller.policy.BoosterRecoveryPolicy.load(spec,name->{
                try{return Files.readAllBytes(root.resolve(prefix+path(name)));}
                catch(IOException error){throw new IllegalArgumentException("Missing recovery resource "+name,error);}
            });
            if(capabilities.has("head"))for(var value:capabilities.getAsJsonArray("head"))check(value.getAsDouble()==0,"policy","unsupported head");
            double[] expectedShot={spec.capabilities.minimumShotSpeed(),spec.capabilities.maximumShotSpeed()};
            var shotRange=capabilities.has("shotSpeed")?capabilities.getAsJsonArray("shotSpeed"):null;
            for(int i=0;i<2;i++)check((shotRange==null?0:shotRange.get(i).getAsDouble())==expectedShot[i],"policy","ball speed capability mismatch");
            for(String name:dev.mujobots.controller.policy.PolicySpec.strings(spec.data,"model_files"))
                check(Files.isRegularFile(root.resolve(prefix+path(name))),"policy","missing model file "+name);
            dev.mujobots.controller.policy.OnnxSignature.validate(
                Files.readAllBytes(root.resolve(prefix+path(string(spec.network,"file")))),spec);
            if(spec.ballNetwork()!=null)dev.mujobots.controller.policy.OnnxSignature.validate(
                Files.readAllBytes(root.resolve(prefix+path(string(spec.ballNetwork(),"file")))),spec,spec.ballNetwork());
            if(spec.data.has("parity"))check(Files.isRegularFile(root.resolve(prefix+path(string(spec.data,"parity")))),"policy","missing parity");
            JsonObject visuals=json(root,prefix+path(string(visual,"file")));
            check(visuals.has("meshes")&&!visuals.getAsJsonArray("meshes").isEmpty(),"policy","visual meshes");
            for(var item:visuals.getAsJsonArray("meshes")) {
                var mesh=item.getAsJsonObject();check(Arrays.asList(spec.bodies).contains(string(mesh,"body")),"policy","visual body");
                String resource=path(string(mesh,"resource"));
                check(Files.isRegularFile(root.resolve(resource.startsWith(ASSETS)?resource:prefix+resource)),"policy","missing visual mesh");
            }
        }
    }
    private static void validatePolicyProfile(Path root,Entry entry,JsonObject selected)throws IOException {
        // Validate the full selected contract without rewriting the physical robot's metadata.
        var spec=new dev.mujobots.controller.policy.PolicySpec(json(root,ASSETS+entry.root()+string(selected,"policy")));
        String prefix=ASSETS+entry.root();
        check(spec.id.equals(entry.id())&&spec.mjcf.equals(string(selected,"mjcf")),"motion","profile identity/MJCF mismatch");
        for(String name:dev.mujobots.controller.policy.PolicySpec.strings(spec.data,"model_files"))
            check(Files.isRegularFile(root.resolve(prefix+path(name))),"motion","missing model file "+name);
        dev.mujobots.controller.policy.OnnxSignature.validate(Files.readAllBytes(root.resolve(prefix+path(string(spec.network,"file")))),spec);
        if(spec.ballNetwork()!=null)dev.mujobots.controller.policy.OnnxSignature.validate(
            Files.readAllBytes(root.resolve(prefix+path(string(spec.ballNetwork(),"file")))),spec,spec.ballNetwork());
        if(spec.data.has("parity"))check(Files.isRegularFile(root.resolve(prefix+path(string(spec.data,"parity")))),"motion","missing parity");
        if(spec.capabilities.recovery())dev.mujobots.controller.policy.BoosterRecoveryPolicy.load(spec,name->{
            try{return Files.readAllBytes(root.resolve(prefix+path(name)));}
            catch(IOException error){throw new IllegalArgumentException("Missing recovery resource "+name,error);}
        });
    }
    private static void validateExhibit(Path root,Entry entry)throws IOException {
        String prefix=ASSETS+entry.root();JsonObject robot=json(root,prefix+"robot.json");
        check(string(robot,"format").equals("mujobots-exhibit")&&robot.get("version").getAsInt()==1&&string(robot,"id").equals(entry.id()),"exhibit","robot.json identity/format mismatch");
        for(String k:List.of("name","nameZh","maker","category","licenseSpdx","source","blurb","blurbZh")) {
            check(robot.has(k)&&robot.get(k).isJsonPrimitive()&&robot.getAsJsonPrimitive(k).isString(),"exhibit","missing string "+k);
        }
        check(robot.has("year")&&(robot.get("year").isJsonNull()||(robot.get("year").isJsonPrimitive()&&robot.getAsJsonPrimitive("year").isNumber()&&robot.get("year").getAsString().matches("-?[0-9]+")))&&robot.has("dof")&&robot.get("dof").isJsonPrimitive()&&robot.getAsJsonPrimitive("dof").isNumber()&&robot.get("dof").getAsString().matches("[0-9]+")&&robot.has("heightMetres")&&robot.get("heightMetres").isJsonPrimitive()&&robot.getAsJsonPrimitive("heightMetres").isNumber()&&Double.isFinite(robot.get("heightMetres").getAsDouble())&&robot.get("heightMetres").getAsDouble()>0,"exhibit","invalid year/dof/heightMetres");
        JsonArray bodies=array(robot,"bodies"),meshes=array(robot,"meshes");
        check(!bodies.isEmpty()&&new HashSet<>(bodies.asList()).size()==bodies.size()&&!meshes.isEmpty(),"exhibit","invalid bodies/meshes");
        JsonObject clips=robot.getAsJsonObject("clips");check(clips!=null&&!clips.isEmpty()&&clips.has(string(robot,"defaultClip")),"exhibit","missing clips/defaultClip");
        long triangles=0;
        for(JsonElement value:meshes) {
            JsonObject mesh=value.getAsJsonObject();check(bodies.asList().contains(new JsonPrimitive(string(mesh,"body"))),"exhibit","mesh body missing");
            JsonArray color=array(mesh,"color");check(color.size()==4,"exhibit","invalid mesh material");
            for(JsonElement c:color)check(c.isJsonPrimitive()&&c.getAsJsonPrimitive().isNumber()&&Double.isFinite(c.getAsDouble()),"exhibit","invalid mesh material");
            for(String k:List.of("metallic","smoothness"))check(mesh.has(k)&&mesh.get(k).isJsonPrimitive()&&mesh.getAsJsonPrimitive(k).isNumber()&&Double.isFinite(mesh.get(k).getAsDouble()),"exhibit","invalid mesh material");
            ByteBuffer b=buffer(root,prefix+path(string(mesh,"resource")),16);
            check(b.getInt()==0x314d5652&&b.getInt()==1,"exhibit","invalid RVM1 header");int vertices=b.getInt(),faces=b.getInt();
            check(vertices>0&&faces>0&&faces%3==0&&b.remaining()==(long)vertices*32+(long)faces*4,"exhibit","invalid RVM1 layout");
            for(long i=0;i<(long)vertices*8;i++)check(Float.isFinite(b.getFloat()),"exhibit","non-finite mesh");
            while(b.hasRemaining()){long index=Integer.toUnsignedLong(b.getInt());check(index<vertices,"exhibit","mesh index out of range");}
            triangles+=faces/3;
        }
        check(triangles<=50000,"exhibit","triangle budget exceeded: "+triangles+" > 50000");
        for(var value:clips.entrySet()) {
            JsonObject clip=value.getValue().getAsJsonObject();string(clip,"label");
            check(clip.has("loop")&&clip.get("loop").isJsonPrimitive()&&clip.getAsJsonPrimitive("loop").isBoolean(),"exhibit","invalid clip label/loop");
            ByteBuffer b=buffer(root,prefix+path(string(clip,"resource")),20);
            check(b.getInt()==0x31524d52&&b.getInt()==1,"exhibit","invalid RMR1 header");int links=b.getInt(),frames=b.getInt();float fps=b.getFloat();
            check(links==bodies.size()&&frames>0&&Float.isFinite(fps)&&fps>0&&fps<=1000&&b.remaining()==(long)frames*(3L+links*7L)*4,"exhibit","invalid RMR1 layout");
            for(int f=0;f<frames;f++){
                for(int i=0;i<3;i++)check(Float.isFinite(b.getFloat()),"exhibit","non-finite clip");
                for(int link=0;link<links;link++) {
                    for(int i=0;i<3;i++)check(Float.isFinite(b.getFloat()),"exhibit","non-finite clip");
                    double norm=0;for(int i=0;i<4;i++){float q=b.getFloat();check(Float.isFinite(q),"exhibit","non-finite clip");norm+=q*q;}
                    check(Math.abs(norm-1)<=.02,"exhibit","clip quaternion is not normalized");
                }
            }
        }
    }
    private static ByteBuffer buffer(Path root,String name,int header)throws IOException {
        byte[] bytes=Files.readAllBytes(root.resolve(path(name)));check(bytes.length>=header,"exhibit","truncated header "+name);return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
