package dev.mujobots.pack;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Accepted mod roots, not the aggregate Fabric classpath, own executable data. */
final class PackAssets {
    private final Map<String,Path> files=new HashMap<>();
    void add(Path root)throws IOException {
        Map<String,Path> incoming=new HashMap<>();
        try(var walk=Files.walk(root.resolve("assets/mujobots"))) {
            for(Path path:walk.filter(Files::isRegularFile).toList()) {
                String name=root.relativize(path).toString().replace('\\','/');Path existing=files.get(name);
                if(existing!=null&&Files.mismatch(existing,path)!=-1)throw new IllegalArgumentException("coverage: conflicting asset path "+name);
                incoming.put(name,path);
            }
        }
        incoming.forEach(files::putIfAbsent);
    }
    boolean contains(String name){return files.containsKey(name);}
    InputStream open(String name) {
        Path path=files.get(name);if(path==null)return null;
        try{return Files.newInputStream(path);}catch(IOException error){throw new UncheckedIOException(error);}
    }
}
