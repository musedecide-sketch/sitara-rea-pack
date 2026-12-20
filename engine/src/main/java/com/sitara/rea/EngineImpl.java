package com.sitara.rea;

import expo.modules.sitaranative.ReaEngine;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import jadx.api.JadxArgs;
import jadx.api.JadxDecompiler;
import jadx.api.JavaClass;

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.MultiDexContainer;

/**
 * Sitara REA engine pack entry point. Loaded by the host app with
 * DexClassLoader; implements the host ReaEngine interface (compileOnly,
 * not bundled). jadx for inspect/search/decompile, baksmali for smali,
 * apktool (reflective, decode-only) for resources.
 *
 * Rules: TCCL set to the pack classloader around jadx/apktool calls
 * (ServiceLoader plugin discovery), decompiler cached per APK file,
 * every output capped. Only bridge-safe types cross the interface.
 */
public class EngineImpl implements ReaEngine {

    static final int MAX_SEARCH_RESULTS = 200;
    static final int MAX_CODE_CHARS = 120_000;
    static final int MAX_MANIFEST_CHARS = 60_000;
    static final int MAX_RESOURCE_FILES = 300;

    // Single-entry decompiler cache (one APK at a time on a phone).
    private static String cachedKey;
    private static JadxDecompiler cachedJadx;

    public EngineImpl() {
    }

    // ------------------------------------------------------------------
    // inspect / search / decompile (jadx)
    // ------------------------------------------------------------------

    @Override
    public Map<String, Object> inspectPackage(String apkPath) throws Exception {
        return withPackClassLoader(() -> {
            JadxDecompiler jadx = decompilerFor(apkPath);
            List<JavaClass> classes = jadx.getClasses();
            Set<String> packages = new TreeSet<>();
            for (JavaClass cls : classes) {
                String pkg = cls.getPackage();
                if (pkg != null && !pkg.isEmpty()) {
                    packages.add(pkg);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("engine", "jadx + apktool/smali (Sitara REA pack)");
            out.put("apkPath", apkPath);
            out.put("classCount", classes.size());
            out.put("packageCount", packages.size());
            List<String> pkgSample = new ArrayList<>(packages);
            out.put("packages", pkgSample.subList(0, Math.min(pkgSample.size(), 100)));
            return out;
        });
    }

    @Override
    public List<String> searchClasses(String apkPath, String query) throws Exception {
        return withPackClassLoader(() -> {
            String q = query == null ? "" : query.toLowerCase();
            List<String> hits = new ArrayList<>();
            for (JavaClass cls : decompilerFor(apkPath).getClasses()) {
                String full = cls.getFullName();
                if (q.isEmpty() || full.toLowerCase().contains(q)) {
                    hits.add(full);
                    if (hits.size() >= MAX_SEARCH_RESULTS) {
                        break;
                    }
                }
            }
            Collections.sort(hits);
            return hits;
        });
    }

    @Override
    public String decompileClass(String apkPath, String className) throws Exception {
        return withPackClassLoader(() -> {
            JavaClass cls = findClass(decompilerFor(apkPath), className);
            if (cls == null) {
                throw new IllegalArgumentException(
                        "Class not found: " + className + " (use searchClasses for exact names)");
            }
            String code = cls.getCode();
            if (code == null || code.isEmpty()) {
                code = "// jadx produced no code for " + className
                        + " (try smali view)";
            }
            return cap(code, MAX_CODE_CHARS);
        });
    }

    private static JavaClass findClass(JadxDecompiler jadx, String className) {
        // Exact full name, then raw (pre-alias) name, then simple-name suffix.
        for (JavaClass cls : jadx.getClasses()) {
            if (cls.getFullName().equals(className)) {
                return cls;
            }
        }
        for (JavaClass cls : jadx.getClasses()) {
            if (cls.getRawName().equals(className)) {
                return cls;
            }
        }
        JavaClass suffix = null;
        for (JavaClass cls : jadx.getClasses()) {
            if (cls.getFullName().endsWith("." + className)) {
                if (suffix != null) {
                    return null; // ambiguous simple name
                }
                suffix = cls;
            }
        }
        return suffix;
    }

    private static synchronized JadxDecompiler decompilerFor(String apkPath) throws IOException {
        File apk = new File(apkPath);
        if (!apk.isFile()) {
            throw new IllegalArgumentException("APK not found: " + apkPath);
        }
        String key = apk.getAbsolutePath() + "|" + apk.length() + "|" + apk.lastModified();
        if (cachedJadx != null && key.equals(cachedKey)) {
            return cachedJadx;
        }
        closeCached();
        JadxArgs args = new JadxArgs();
        args.setInputFile(apk);
        args.setSkipResources(true); // resources go through apktool instead
        args.setThreadsCount(Math.max(1, Math.min(4,
                Runtime.getRuntime().availableProcessors() - 1)));
        JadxDecompiler jadx = new JadxDecompiler(args);
        jadx.load();
        cachedKey = key;
        cachedJadx = jadx;
        return jadx;
    }

    private static synchronized void closeCached() {
        if (cachedJadx != null) {
            try {
                cachedJadx.close();
            } catch (Exception ignored) {
            }
            cachedJadx = null;
            cachedKey = null;
        }
    }

    // ------------------------------------------------------------------
    // smali (baksmali / dexlib2)
    // ------------------------------------------------------------------

    @Override
    public String smaliView(String apkPath, String className) throws Exception {
        return withPackClassLoader(() -> {
            File apk = new File(apkPath);
            if (!apk.isFile()) {
                throw new IllegalArgumentException("APK not found: " + apkPath);
            }
            String descriptor = "L" + className.replace('.', '/') + ";";
            MultiDexContainer<? extends DexBackedDexFile> container =
                    DexFileFactory.loadDexContainer(apk, Opcodes.getDefault());
            for (String entry : container.getDexEntryNames()) {
                DexBackedDexFile dex = container.getEntry(entry).getDexFile();
                for (ClassDef classDef : dex.getClasses()) {
                    if (descriptor.equals(classDef.getType())) {
                        StringWriter sw = new StringWriter();
                        BaksmaliWriter writer = new BaksmaliWriter(new BufferedWriter(sw));
                        new ClassDefinition(new BaksmaliOptions(), classDef).writeTo(writer);
                        writer.flush();
                        return cap(sw.toString(), MAX_CODE_CHARS);
                    }
                }
            }
            throw new IllegalArgumentException(
                    "Class not found in dex: " + className + " (use searchClasses for exact names)");
        });
    }

    // ------------------------------------------------------------------
    // resources (apktool, decode-only, reflective)
    // ------------------------------------------------------------------
    // Apktool 3.x API: brut.androlib.ApkDecoder(Config, ExtFile).decode(File)
    // with public Config fields (decodeSources/decodeResources enums,
    // forceDelete, frameworkDir...). Called reflectively so enum/field
    // naming differences fail with a clear message instead of a linkage
    // error, and so the pack still loads if apktool internals shift.
    // No rebuild: aapt2 desktop binaries are stripped from the pack.

    @Override
    public Map<String, Object> decodeResources(String apkPath) throws Exception {
        return withPackClassLoader(() -> {
            File apk = new File(apkPath);
            if (!apk.isFile()) {
                throw new IllegalArgumentException("APK not found: " + apkPath);
            }
            File tmpRoot = new File(System.getProperty("java.io.tmpdir", "/data/local/tmp"),
                    "sitara-rea-decode");
            File outDir = new File(tmpRoot, "out-" + System.currentTimeMillis());
            File frameworkDir = new File(tmpRoot, "framework");
            //noinspection ResultOfMethodCallIgnored
            frameworkDir.mkdirs();
            // apktool resolves its framework cache under user.home on desktop;
            // point it at writable app storage if home is not writable.
            String home = System.getProperty("user.home", "");
            if (home.isEmpty() || !new File(home).canWrite()) {
                System.setProperty("user.home", tmpRoot.getAbsolutePath());
            }
            try {
                ClassLoader cl = EngineImpl.class.getClassLoader();
                Class<?> configCls = Class.forName("brut.androlib.Config", true, cl);
                Object config = newConfig(configCls);
                setEnumField(config, "decodeSources", "NONE");
                setEnumField(config, "decodeResources", "FULL");
                setFieldIfPresent(config, "forceDelete", true);
                setFieldIfPresent(config, "frameworkDir", frameworkDir);
                setFieldIfPresent(config, "jobs", 1);
                setFieldIfPresent(config, "keepBrokenResources", true);

                Class<?> extFileCls = Class.forName("brut.directory.ExtFile", true, cl);
                Object extFile = extFileCls.getConstructor(File.class).newInstance(apk);
                Class<?> decoderCls = Class.forName("brut.androlib.ApkDecoder", true, cl);
                Object decoder = newDecoder(decoderCls, configCls, config, extFileCls, extFile);
                Method decode = decoderCls.getMethod("decode", File.class);
                decode.invoke(decoder, outDir);

                List<String> files = new ArrayList<>();
                collectFiles(outDir, outDir, files);
                Collections.sort(files);
                String manifest = "";
                File manifestFile = new File(outDir, "AndroidManifest.xml");
                if (manifestFile.isFile()) {
                    manifest = cap(new String(Files.readAllBytes(manifestFile.toPath()),
                            StandardCharsets.UTF_8), MAX_MANIFEST_CHARS);
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("engine", "apktool (decode-only)");
                out.put("fileCount", files.size());
                out.put("files", files.subList(0, Math.min(files.size(), MAX_RESOURCE_FILES)));
                out.put("manifest", manifest);
                return out;
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getTargetException();
                throw new IllegalStateException(
                        "apktool decode failed: " + cause.getClass().getSimpleName()
                                + ": " + cause.getMessage(), cause);
            } finally {
                deleteTree(outDir);
            }
        });
    }

    private static Object newConfig(Class<?> configCls) throws Exception {
        try {
            Constructor<?> ctor = configCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (NoSuchMethodException e) {
            // Singleton-style Config in some versions.
            Method getInstance = configCls.getMethod("getInstance");
            return getInstance.invoke(null);
        }
    }

    private static Object newDecoder(Class<?> decoderCls, Class<?> configCls, Object config,
                                     Class<?> extFileCls, Object extFile) throws Exception {
        try {
            return decoderCls.getConstructor(configCls, extFileCls).newInstance(config, extFile);
        } catch (NoSuchMethodException e) {
            return decoderCls.getConstructor(configCls, File.class)
                    .newInstance(config, ((File) extFile));
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void setEnumField(Object target, String name, String constant) {
        try {
            Field field = target.getClass().getField(name);
            Object value = Enum.valueOf((Class<Enum>) field.getType(), constant);
            field.set(target, value);
        } catch (Exception ignored) {
            // Field/enum naming differs in this apktool version; defaults apply.
        }
    }

    private static void setFieldIfPresent(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getField(name);
            field.set(target, value);
        } catch (Exception ignored) {
        }
    }

    private static void collectFiles(File root, File dir, List<String> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collectFiles(root, child, out);
            } else {
                out.add(root.toPath().relativize(child.toPath()).toString());
            }
        }
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private interface PackCall<T> {
        T run() throws Exception;
    }

    /**
     * jadx/apktool discover plugins/resources through the thread context
     * classloader; inside DexClassLoader that must be the pack loader,
     * not the host app loader.
     */
    private static <T> T withPackClassLoader(PackCall<T> call) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(EngineImpl.class.getClassLoader());
        try {
            return call.run();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static String cap(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars)
                + "\n…[truncated at " + maxChars + " chars by REA engine]";
    }
}
