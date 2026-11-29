package dev.mujobots.pack;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Verified inert candidate assets. This schema never grants a runtime capability. */
public final class LocalPackSupplement {
    private LocalPackSupplement() {}
    private static void check(boolean valid,String message) {
        if(!valid)throw new IllegalArgumentException("supplement: "+message);
    }
    private static String text(JsonObject data,String key) {
        var value=data.get(key);
        check(value!=null&&value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString(),"string "+key);
        return value.getAsString();
    }
    public static void validate(Path pack,String prefix,String robotId,JsonObject robot)throws IOException {
        if(!robot.has("supplements"))return;
        check(robot.get("supplements").isJsonArray(),"catalog pointers must be an array");
        Set<String> pointers=new HashSet<>();
        for(var value:robot.getAsJsonArray("supplements")) {
            check(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString(),"catalog pointer");
            String pointer=PackValidator.path(value.getAsString());
            check(pointers.add(pointer)&&pointer.startsWith("supplements/")&&pointer.endsWith("/catalog.json"),
                "catalog path or duplicate pointer");
            var catalog=JsonParser.parseString(Files.readString(pack.resolve(prefix+pointer))).getAsJsonObject();
            check(text(catalog,"format").equals("mujobots-local-supplement")
                &&catalog.has("version")&&catalog.get("version").isJsonPrimitive()
                &&catalog.getAsJsonPrimitive("version").isNumber()&&catalog.get("version").getAsString().equals("1")
                &&text(catalog,"robot_id").equals(robotId),"catalog identity");
            check(text(catalog,"status").equals("candidate-data-only")&&catalog.has("runtime_enabled")
                &&catalog.get("runtime_enabled").isJsonPrimitive()
                &&catalog.getAsJsonPrimitive("runtime_enabled").isBoolean()
                &&!catalog.get("runtime_enabled").getAsBoolean(),"candidate assets cannot enable runtime capabilities");
            check(text(catalog,"source_image").matches("sha256:[0-9a-f]{64}"),"pinned source image");
            check(catalog.has("files")&&catalog.get("files").isJsonArray()
                &&!catalog.getAsJsonArray("files").isEmpty(),"empty file catalog");
            Path base=pack.resolve(prefix+pointer).getParent();
            Set<String> seen=new HashSet<>();
            for(var item:catalog.getAsJsonArray("files")) {
                var record=item.getAsJsonObject();
                String file=PackValidator.path(text(record,"file"));
                check(!file.contains(":")&&seen.add(file)&&!file.equals("catalog.json"),"file path or duplicate");
                check(Set.of("recovery-model","recovery-reference","motion","ball-model","walk-model","config")
                    .contains(text(record,"kind")),"unknown asset kind");
                String source=text(record,"source");
                check(source.startsWith("/opt/booster/Gait/")&&!source.contains("\\")
                    &&Arrays.stream(source.substring(1).split("/",-1))
                        .noneMatch(part->part.isEmpty()||part.equals(".")||part.equals("..")),"original image path");
                String digest=text(record,"sha256");
                check(digest.matches("[0-9a-f]{64}"),"SHA-256");
                var size=record.get("bytes");
                check(size!=null&&size.isJsonPrimitive()&&size.getAsJsonPrimitive().isNumber()
                    &&size.getAsString().matches("[0-9]+")&&size.getAsLong()>0,"positive file size");
                Path path=base.resolve(file);
                check(path.toRealPath().startsWith(base.toRealPath()),"file escapes supplement directory");
                byte[] payload=Files.readAllBytes(path);
                check(payload.length==size.getAsLong(),"file size mismatch: "+file);
                try {
                    check(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload)).equals(digest),
                        "file hash mismatch: "+file);
                }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
            }
        }
    }
}
