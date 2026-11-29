package dev.mujobots.controller;

import org.junit.jupiter.api.Test;
import java.net.URL;
import static org.junit.jupiter.api.Assertions.*;

class OnnxRuntimeSupportTest {
    @Test void distinguishesMissingModFromUnsupportedNative() {
        var missing=new ClassLoader(null){};
        assertTrue(OnnxRuntimeSupport.diagnose(missing,"Linux","aarch64").contains("library mod missing"));
        var installed=new ClassLoader(null){
            @Override public URL getResource(String name){return OnnxRuntimeSupportTest.class.getResource("OnnxRuntimeSupportTest.class");}
        };
        assertTrue(OnnxRuntimeSupport.diagnose(installed,"Linux","aarch64").contains("no native for linux-aarch64"));
        assertTrue(OnnxRuntimeSupport.diagnose(installed,"Mac OS X","x86_64").contains("no native for osx-x64"));
    }
}
