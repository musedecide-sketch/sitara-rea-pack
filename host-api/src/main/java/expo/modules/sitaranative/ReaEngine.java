package expo.modules.sitaranative;

import java.util.List;
import java.util.Map;

/**
 * REA full-engine interface (pure Java on purpose).
 *
 * The jadx + apktool/smali engine ships as a downloadable pack (dex jar)
 * loaded with DexClassLoader; the pack's com.sitara.rea.EngineImpl is
 * compiled against a copy of this interface (compileOnly) and must NOT
 * bundle it, so the host class identity is shared. No Kotlin types in
 * signatures: only String / List / Map cross the boundary, and map values
 * must be bridge-safe (String, Number, Boolean, List, Map, null).
 *
 * Keep in sync with rea-pack/host-api copy of this file.
 */
public interface ReaEngine {
    Map<String, Object> inspectPackage(String apkPath) throws Exception;

    List<String> searchClasses(String apkPath, String query) throws Exception;

    String decompileClass(String apkPath, String className) throws Exception;

    Map<String, Object> decodeResources(String apkPath) throws Exception;

    String smaliView(String apkPath, String className) throws Exception;
}
