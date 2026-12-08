import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.builder.BuilderInstruction;
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Field;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import com.android.tools.smali.dexlib2.iface.reference.TypeReference;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import com.android.tools.smali.smali.Smali;
import com.android.tools.smali.smali.SmaliOptions;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Fixes three ways Google Photos' on-device editing tools stay unavailable or break when the app runs on a
 * GmsCore that is not Google's (MicroG-RE). Both are found by structure and by stable strings, never
 * by obfuscated names. The DEX files are rewritten with dexlib2; nothing else changes. Run by
 * src/core/dexRewrite.ts, which documents the surrounding build step.
 *
 * 1. Missing model groups. Photos compiles a default definition (name, download URLs, sizes,
 *    checksums) of every model group into the app as the default of a configuration flag. The Mobile
 *    Data Download (MDD) populators read the group list and every group from GmsCore through a content
 *    provider and use no default. GmsCore only forwards flags the server sets, so groups the server
 *    leaves at their default (portrait_segmenter, sky_preprocessed3_image, preprocessed6_image, ...)
 *    are never registered and Portrait blur and Magic Eraser cannot install their models. The populator
 *    is redirected to LmorpheMddDefaults;, which supplies the compiled default when the server sends
 *    none and appends the wanted groups to the group list. The populator is left alone, and the reason
 *    is printed, unless every class, method and field the helper uses is public or in the root package.
 *
 * 2. Feature gates that the server never opened for this client. A gate is a named flag, created as
 *    Flags.d("debug.photos.NAME").i(supplier). Forcing a gate replaces its supplier with
 *    LmorpheTrueSupplier;, which always answers true.
 *
 * 3. Editor effects that must stay hidden. The editor builds its set of supported effect types in one method, with a
 *    statement `set.add(Effect.X)` per effect, some behind the switches of (2). --drop-effects MOVE,TWEAK removes the
 *    statements for those effects. R8 renames the constants, but the enum's static initializer passes their names to
 *    the constructor, which maps each name to its field. Other enums can share the names (the tool list does); the
 *    tool uses the one whose constants a method adds to a set.
 *
 * Usage: java -cp morphe-cli.jar MddModelDefaults.java --out <dir> [--groups a,b,c]
 *            [--force-true name1,name2] [--drop-effects E1,E2] [--context other.dex]... <dex>...
 * Every input DEX is searched, and all of them are used for lookups across DEX files. Each input that
 * needed a change is written to <dir>/<same name>, reloaded and decoded again as a check. Prints one
 * JSON line: {"patched":bool,"changes":[...],"notes":[...]}. Exit code 0 when something was patched,
 * 3 when nothing matched, 4 when a written file fails the check, 2 for bad arguments.
 */
public class MddModelDefaults {
    static final String DEFAULTS_HELPER = "LmorpheMddDefaults;";
    static final String TRUE_HELPER = "LmorpheTrueSupplier;";
    static final String[] DEFAULT_GROUPS = {
        "portrait_segmenter", "portrait_preprocessed_image", "landscape_preprocessed2_image",
        "sky_preprocessed3_image", "preprocessed6_image", "preprocessed7_image",
        "photos_landscape_enhance_video", "buttercup", "ninjask", "foreground_object_segmentation",
    };
    static final Pattern FLAG_ID = Pattern.compile("^\\d{4,10}$");
    static final String BOOLEAN_SUPPLIER = "Ljava/util/function/BooleanSupplier;";

    // Helper classes already added to some DEX of this run.
    static final Set<String> helpersAdded = new HashSet<>();
    static final List<String> report = new ArrayList<>();
    // Why a part of the fix was left out, for the build log.
    static final Set<String> notes = new java.util.LinkedHashSet<>();
    // File name of the DEX being processed, recorded with each change.
    static String currentDex = "";

    public static void main(String[] args) throws Exception {
        File outDir = null;
        List<String> wanted = new ArrayList<>(Arrays.asList(DEFAULT_GROUPS));
        List<String> forceTrue = new ArrayList<>();
        List<String> dropEffects = new ArrayList<>();
        List<File> context = new ArrayList<>();
        List<File> inputs = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--out": outDir = new File(args[++i]); break;
                case "--groups": wanted = new ArrayList<>(Arrays.asList(args[++i].split(","))); break;
                case "--force-true": forceTrue = new ArrayList<>(Arrays.asList(args[++i].split(","))); break;
                case "--drop-effects": dropEffects = new ArrayList<>(Arrays.asList(args[++i].split(","))); break;
                case "--context": context.add(new File(args[++i])); break;
                default: inputs.add(new File(args[i]));
            }
        }
        if (outDir == null || inputs.isEmpty()) {
            System.err.println("usage: MddModelDefaults --out <dir> [--groups a,b] [--force-true n1,n2] [--drop-effects E1,E2] [--context f]... <dex>...");
            System.exit(2);
        }
        outDir.mkdirs();

        // Class definitions of every DEX, for lookups that cross DEX files.
        Map<String, ClassDef> lookup = new HashMap<>();
        for (File f : inputs) for (ClassDef c : DexFileFactory.loadDexFile(f, Opcodes.getDefault()).getClasses()) lookup.put(c.getType(), c);
        for (File f : context) for (ClassDef c : DexFileFactory.loadDexFile(f, Opcodes.getDefault()).getClasses()) lookup.put(c.getType(), c);

        Plan plan = planPopulator(lookup, wanted);
        String[] effectEnum = new String[1];
        Map<String, String> effectFields = dropEffects.isEmpty() ? null : findEffectEnum(lookup, dropEffects, effectEnum);
        int patchedFiles = 0;
        for (File in : inputs) {
            DexBackedDexFile dex = DexFileFactory.loadDexFile(in, Opcodes.getDefault());
            currentDex = in.getName();
            Map<String, ClassDef> replaced = new LinkedHashMap<>();
            List<File> helperSources = new ArrayList<>();
            File tmp = Files.createTempDirectory("mdd-defaults").toFile();
            try {

                if (!forceTrue.isEmpty()) forceGates(dex, forceTrue, replaced, helperSources, tmp);
                if (effectFields != null) dropEffects(dex, effectEnum[0], effectFields, dropEffects, replaced);
                if (plan != null) patchPopulator(plan, dex, replaced, helperSources, tmp);

                if (replaced.isEmpty()) continue;
                DexPool pool = new DexPool(dex.getOpcodes());
                for (ClassDef c : dex.getClasses()) pool.internClass(replaced.getOrDefault(c.getType(), c));
                if (!helperSources.isEmpty()) {
                    SmaliOptions options = new SmaliOptions();
                    options.apiLevel = 24;
                    options.outputDexFile = new File(tmp, "helper.dex").getPath();
                    List<String> paths = new ArrayList<>();
                    for (File f : helperSources) paths.add(f.getPath());
                    if (!Smali.assemble(options, paths)) { System.err.println("helper smali did not assemble"); System.exit(4); }
                    for (ClassDef c : DexFileFactory.loadDexFile(new File(options.outputDexFile), Opcodes.getDefault()).getClasses()) pool.internClass(c);
                }
                File written = new File(outDir, in.getName());
                pool.writeTo(new FileDataStore(written));
                Set<String> expected = new HashSet<>(replaced.keySet());
                for (File h : helperSources) expected.add(h.getName().replace(".smali", ";"));
                verifyOutput(written, expected);
                patchedFiles++;
            } finally {
                deleteTree(tmp);
            }
        }
        if (plan != null && report.stream().noneMatch(r -> r.contains("\"populator\""))) notes.add("populator: not patched");
        for (String g : forceTrue) {
            if (report.stream().noneMatch(r -> r.contains("\"gate\":\"" + g + "\""))) notes.add("gate " + g + " not found");
        }
        if (effectFields != null) {
            if (report.stream().noneMatch(r -> r.contains("\"dropEffect\""))) notes.add("effects: no supported-effects builder found");
            for (String e : dropEffects) {
                if (effectFields.containsKey(e) && report.stream().noneMatch(r -> r.contains("\"dropEffect\":\"" + e + "\""))) notes.add("effect " + e + " was not removed");
            }
        }
        if (patchedFiles == 0) {
            System.out.println("{\"patched\":false,\"changes\":[],\"notes\":" + json(new ArrayList<>(notes)) + "}");
            System.exit(3);
        }
        System.out.println("{\"patched\":true,\"changes\":[" + String.join(",", report) + "],\"notes\":" + json(new ArrayList<>(notes)) + "}");
    }

    // ---- 2. forced gates ---------------------------------------------------------------------

    static void forceGates(DexBackedDexFile dex, List<String> names, Map<String, ClassDef> replaced,
                           List<File> helperSources, File tmp) throws Exception {
        for (ClassDef c : dex.getClasses()) {
            List<Method> methods = new ArrayList<>();
            boolean changed = false;
            for (Method m : c.getMethods()) {
                MethodImplementation impl = m.getImplementation();
                if (impl == null || !hasString(impl, names)) { methods.add(m); continue; }
                MutableMethodImplementation mut = new MutableMethodImplementation(impl);
                int done = patchGates(mut, names, c.getType() + "->" + m.getName());
                if (done == 0) { methods.add(m); continue; }
                changed = true;
                methods.add(withImplementation(m, mut));
            }
            if (changed) {
                replaced.put(c.getType(), withMethods(c, methods));
                if (helperSources.stream().noneMatch(f -> f.getName().equals("LmorpheTrueSupplier.smali")) && helpersAdded.add(TRUE_HELPER)) {
                    helperSources.add(write(tmp, "LmorpheTrueSupplier.smali", TRUE_SUPPLIER_SMALI));
                }
            }
        }
    }

    static boolean hasString(MethodImplementation impl, List<String> names) {
        for (Instruction ins : impl.getInstructions()) {
            if (ins.getOpcode() == Opcode.CONST_STRING || ins.getOpcode() == Opcode.CONST_STRING_JUMBO) {
                String s = ((StringReference) ((ReferenceInstruction) ins).getReference()).getString();
                if (names.contains(s)) return true;
            }
        }
        return false;
    }

    /** Before each `Flag.i(BooleanSupplier)` call that follows a named const-string, load our always-true supplier. */
    static int patchGates(MutableMethodImplementation impl, List<String> names, String where) {
        int done = 0;
        for (int i = 0; i < impl.getInstructions().size(); i++) {
            BuilderInstruction bi = impl.getInstructions().get(i);
            if (bi.getOpcode() != Opcode.CONST_STRING && bi.getOpcode() != Opcode.CONST_STRING_JUMBO) continue;
            String s = ((StringReference) ((ReferenceInstruction) bi).getReference()).getString();
            if (!names.contains(s)) continue;
            for (int j = i + 1; j < Math.min(impl.getInstructions().size(), i + 24); j++) {
                BuilderInstruction cj = impl.getInstructions().get(j);
                if (cj.getOpcode() != Opcode.INVOKE_VIRTUAL) continue;
                MethodReference r = (MethodReference) ((ReferenceInstruction) cj).getReference();
                if (r.getParameterTypes().size() != 1 || !r.getParameterTypes().get(0).toString().equals(BOOLEAN_SUPPLIER)) continue;
                int supplierReg = ((BuilderInstruction35c) cj).getRegisterD();
                impl.addInstruction(j, new BuilderInstruction21c(Opcode.NEW_INSTANCE, supplierReg, new ImmutableTypeReference(TRUE_HELPER)));
                impl.addInstruction(j + 1, new BuilderInstruction35c(Opcode.INVOKE_DIRECT, 1, supplierReg, 0, 0, 0, 0,
                    new ImmutableMethodReference(TRUE_HELPER, "<init>", List.of(), "V")));
                report.add("{\"gate\":\"" + s + "\",\"in\":\"" + where + "\",\"dex\":\"" + currentDex + "\"}");
                done++;
                i = j + 2;
                break;
            }
        }
        return done;
    }



    // ---- 3. editor effects to hide ---------------------------------------------------------------

    static final Pattern CONSTANT_NAME = Pattern.compile("^[A-Z][A-Z0-9_]*$");

    /**
     * Finds the enum of editor effect types and maps the name of each wanted constant to its field. R8 renames
     * the fields but leaves the names, which the enum's static initializer passes to its constructor.
     */
    static Map<String, String> findEffectEnum(Map<String, ClassDef> lookup, List<String> names, String[] enumType) {
        List<String> types = new ArrayList<>();
        List<Map<String, String>> candidates = new ArrayList<>();
        for (ClassDef c : lookup.values()) {
            if ((c.getAccessFlags() & AccessFlags.ENUM.getValue()) == 0) continue;
            for (Method m : c.getMethods()) {
                if (!m.getName().equals("<clinit>") || m.getImplementation() == null) continue;
                Map<String, String> byName = new HashMap<>();
                String last = null;
                int since = 99;
                for (Instruction ins : m.getImplementation().getInstructions()) {
                    Opcode op = ins.getOpcode();
                    since++;
                    if (op == Opcode.CONST_STRING || op == Opcode.CONST_STRING_JUMBO) {
                        last = ((StringReference) ((ReferenceInstruction) ins).getReference()).getString();
                        since = 0;
                    } else if (op == Opcode.SPUT_OBJECT && last != null && since < 12) {
                        FieldReference f = (FieldReference) ((ReferenceInstruction) ins).getReference();
                        if (f.getDefiningClass().equals(c.getType()) && f.getType().equals(c.getType())
                            && CONSTANT_NAME.matcher(last).matches()) byName.put(last, f.getName());
                    }
                }
                if (byName.size() >= 10 && byName.keySet().containsAll(names)) { types.add(c.getType()); candidates.add(byName); }
            }
        }
        // Several enums can list the same names (the editor's tool list does too). The effect types are the one
        // whose constants a method adds, one statement each, to the set of supported effects.
        int chosen = -1;
        for (int i = 0; i < types.size(); i++) {
            if (!hasBuilderMethod(lookup, types.get(i), new HashSet<>(candidates.get(i).values()))) continue;
            if (chosen >= 0) { notes.add("effects: more than one enum is built into a set by a method"); return null; }
            chosen = i;
        }
        if (chosen < 0) { notes.add("effects: no enum with the constants " + names + " is built into a set"); return null; }
        enumType[0] = types.get(chosen);
        return candidates.get(chosen);
    }

    static boolean hasBuilderMethod(Map<String, ClassDef> lookup, String enumType, Set<String> fieldNames) {
        for (ClassDef c : lookup.values()) {
            for (Method m : c.getMethods()) {
                MethodImplementation impl = m.getImplementation();
                if (impl == null || m.getName().equals("<clinit>") || !readsField(impl, enumType, fieldNames)) continue;
                MutableMethodImplementation mut = new MutableMethodImplementation(impl);
                if (statementAdds(mut.getInstructions(), enumType, Collections.emptyMap(), null, null) >= 8) return true;
            }
        }
        return false;
    }

    /**
     * Removes `builder.add(Effect.NAME)` statements for the wanted effects from the method that builds the set of
     * supported editor effects. That method is the one with at least eight such statements in a row of
     * `sget-object <enum constant>; invoke-virtual {builder, constant}` whose result is not used.
     */
    static void dropEffects(DexBackedDexFile dex, String enumType, Map<String, String> fields, List<String> names,
                            Map<String, ClassDef> replaced) {
        Map<String, String> nameOfField = new HashMap<>();
        for (String n : names) nameOfField.put(fields.get(n), n);
        for (ClassDef c : dex.getClasses()) {
            ClassDef base = replaced.getOrDefault(c.getType(), c);
            List<Method> methods = new ArrayList<>();
            boolean changed = false;
            for (Method m : base.getMethods()) {
                MethodImplementation impl = m.getImplementation();
                if (impl == null || m.getName().equals("<clinit>") || !readsField(impl, enumType, nameOfField.keySet())) { methods.add(m); continue; }
                MutableMethodImplementation mut = new MutableMethodImplementation(impl);
                List<String> removed = removeEffectAdds(mut, enumType, nameOfField);
                if (removed.isEmpty()) { methods.add(m); continue; }
                for (String e : removed) report.add("{\"dropEffect\":\"" + e + "\",\"in\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + currentDex + "\"}");
                changed = true;
                methods.add(withImplementation(m, mut));
            }
            if (changed) replaced.put(c.getType(), withMethods(base, methods));
        }
    }

    static boolean readsField(MethodImplementation impl, String type, Set<String> fieldNames) {
        for (Instruction ins : impl.getInstructions()) {
            if (ins.getOpcode() != Opcode.SGET_OBJECT) continue;
            FieldReference f = (FieldReference) ((ReferenceInstruction) ins).getReference();
            if (f.getDefiningClass().equals(type) && fieldNames.contains(f.getName())) return true;
        }
        return false;
    }

    /**
     * Counts `sget-object <constant of enumType>; invoke {builder, constant}` statements whose result is unused. When
     * `nameOfField` maps field names to effect names, the statements for those fields are appended to `drop`
     * (instruction index) and `dropNames`.
     */
    static int statementAdds(List<BuilderInstruction> ins, String enumType, Map<String, String> nameOfField,
                             List<Integer> drop, List<String> dropNames) {
        int adds = 0;
        for (int i = 0; i + 1 < ins.size(); i++) {
            BuilderInstruction a = ins.get(i);
            BuilderInstruction b = ins.get(i + 1);
            if (a.getOpcode() != Opcode.SGET_OBJECT || !(b instanceof BuilderInstruction35c)) continue;
            if (b.getOpcode() != Opcode.INVOKE_VIRTUAL && b.getOpcode() != Opcode.INVOKE_INTERFACE) continue;
            FieldReference f = (FieldReference) ((ReferenceInstruction) a).getReference();
            if (!f.getDefiningClass().equals(enumType) || !f.getType().equals(enumType)) continue;
            BuilderInstruction35c call = (BuilderInstruction35c) b;
            if (call.getRegisterCount() != 2 || call.getRegisterD() != ((OneRegisterInstruction) a).getRegisterA()) continue;
            if (i + 2 < ins.size()) {
                Opcode next = ins.get(i + 2).getOpcode();
                if (next == Opcode.MOVE_RESULT || next == Opcode.MOVE_RESULT_OBJECT || next == Opcode.MOVE_RESULT_WIDE) continue;
            }
            adds++;
            String wanted = nameOfField.get(f.getName());
            if (wanted != null && drop != null) { drop.add(i); dropNames.add(wanted); }
        }
        return adds;
    }

    static List<String> removeEffectAdds(MutableMethodImplementation impl, String enumType, Map<String, String> nameOfField) {
        List<BuilderInstruction> ins = impl.getInstructions();
        List<Integer> drop = new ArrayList<>();
        List<String> dropNames = new ArrayList<>();
        int adds = statementAdds(ins, enumType, nameOfField, drop, dropNames);
        if (adds < 8 || drop.isEmpty()) return new ArrayList<>();
        for (int k = drop.size() - 1; k >= 0; k--) {
            impl.removeInstruction(drop.get(k) + 1);
            impl.removeInstruction(drop.get(k));
        }
        return dropNames;
    }

    // ---- 1. populator defaults ----------------------------------------------------------------

    /** Everything found about the populator by looking across all DEX files. */
    static final class Plan {
        String declaring, parser, flagType, nameField, parseMethod, valueMethod, listType;
        MethodReference iRef, dRef;
        Map<String, String> idToDefault;
        List<String> found;
        ClassDef targetClass;
        Method target;
        int[] callIdx;
        int listRead;
    }

    /**
     * Finds the flag factory with the compiled group defaults and the one populator that reads group
     * flags. Returns null (and records why in `notes`) when this Photos version does not match.
     */
    static Plan planPopulator(Map<String, ClassDef> lookup, List<String> wanted) {
        // 1. The flag factory `i(String, Parser, String)`: many calls in static initializers pass a numeric id and a base64 default.
        Map<String, Map<String, String>> byRef = new HashMap<>();
        Map<String, MethodReference> refs = new HashMap<>();
        for (ClassDef c : lookup.values()) {
            for (Method m : c.getMethods()) {
                MethodImplementation impl = m.getImplementation();
                if (impl == null || !m.getName().equals("<clinit>")) continue;
                Map<Integer, String> strings = new HashMap<>();
                for (Instruction ins : impl.getInstructions()) {
                    Opcode op = ins.getOpcode();
                    if (op == Opcode.CONST_STRING || op == Opcode.CONST_STRING_JUMBO) {
                        strings.put(((OneRegisterInstruction) ins).getRegisterA(),
                            ((StringReference) ((ReferenceInstruction) ins).getReference()).getString());
                    } else if (op == Opcode.INVOKE_VIRTUAL) {
                        MethodReference r = (MethodReference) ((ReferenceInstruction) ins).getReference();
                        List<? extends CharSequence> p = r.getParameterTypes();
                        FiveRegisterInstruction v = (FiveRegisterInstruction) ins;
                        if (p.size() == 3 && p.get(0).toString().equals("Ljava/lang/String;")
                            && p.get(2).toString().equals("Ljava/lang/String;") && v.getRegisterCount() == 4) {
                            String id = strings.get(v.getRegisterD());
                            String def = strings.get(v.getRegisterF());
                            if (id != null && def != null && !def.isEmpty() && FLAG_ID.matcher(id).matches()) {
                                String key = ref(r);
                                refs.put(key, r);
                                byRef.computeIfAbsent(key, k -> new LinkedHashMap<>()).put(id, def);
                            }
                        }
                    }
                }
            }
        }
        String iKey = null;
        for (var e : byRef.entrySet()) if (iKey == null || e.getValue().size() > byRef.get(iKey).size()) iKey = e.getKey();
        if (iKey == null || byRef.get(iKey).size() < 10) {
            notes.add("populator: no flag factory with compiled group defaults found");
            return null;
        }
        Plan p = new Plan();
        p.iRef = refs.get(iKey);
        Map<String, String> defaults = byRef.get(iKey);
        p.idToDefault = new LinkedHashMap<>();
        p.found = new ArrayList<>();
        for (var e : defaults.entrySet()) {
            String name = groupName(e.getValue());
            if (name != null && wanted.contains(name)) { p.idToDefault.put(e.getKey(), e.getValue()); p.found.add(name); }
        }
        for (String w : wanted) if (!p.found.contains(w)) notes.add("populator: no compiled default for group " + w);
        if (p.idToDefault.isEmpty()) return null;

        // 2. The sibling `d(String, Object, Parser)` and the flag class members.
        p.declaring = p.iRef.getDefiningClass();
        p.parser = p.iRef.getParameterTypes().get(1).toString();
        p.flagType = p.iRef.getReturnType();
        ClassDef declaringDef = lookup.get(p.declaring);
        ClassDef flagDef = lookup.get(p.flagType);
        if (declaringDef == null || flagDef == null) { notes.add("populator: flag classes not found"); return null; }
        for (Method m : declaringDef.getMethods()) {
            List<? extends CharSequence> mp = m.getParameterTypes();
            if (mp.size() == 3 && mp.get(0).toString().equals("Ljava/lang/String;")
                && mp.get(1).toString().equals("Ljava/lang/Object;") && mp.get(2).toString().equals(p.parser)
                && m.getReturnType().equals(p.flagType) && !m.getName().equals(p.iRef.getName())) {
                if (!visible(p.declaring, m.getAccessFlags())) { notes.add("populator: flag factory d() is not accessible"); return null; }
                p.dRef = new ImmutableMethodReference(p.declaring, m.getName(),
                    List.of("Ljava/lang/String;", "Ljava/lang/Object;", p.parser), p.flagType);
            }
        }
        if (p.dRef == null) { notes.add("populator: flag factory d() not found"); return null; }
        Method iMethod = findMethod(lookup, p.declaring, p.iRef.getName(),
            List.of("Ljava/lang/String;", p.parser, "Ljava/lang/String;"), p.flagType);
        if (iMethod == null || !visible(iMethod.getDefiningClass(), iMethod.getAccessFlags())) {
            notes.add("populator: flag factory i() is not accessible");
            return null;
        }
        for (Field f : flagDef.getInstanceFields()) {
            if (f.getType().equals("Ljava/lang/String;")) {
                if (p.nameField != null) { notes.add("populator: flag class has several String fields"); return null; }
                if (!visible(p.flagType, f.getAccessFlags())) { notes.add("populator: flag name field is not accessible"); return null; }
                p.nameField = f.getName();
            }
        }
        for (Method m : flagDef.getMethods()) {
            List<? extends CharSequence> mp = m.getParameterTypes();
            if ((m.getAccessFlags() & AccessFlags.ABSTRACT.getValue()) != 0 && mp.size() == 1
                && mp.get(0).toString().equals("Ljava/lang/Object;") && m.getReturnType().equals("Ljava/lang/Object;")) {
                if (!visible(p.flagType, m.getAccessFlags())) { notes.add("populator: flag parse method is not accessible"); return null; }
                p.parseMethod = m.getName();
            }
        }
        if (p.nameField == null || p.parseMethod == null) { notes.add("populator: flag class members not found"); return null; }
        if (!classVisible(lookup, p.declaring) || !classVisible(lookup, p.flagType) || !classVisible(lookup, p.parser)) {
            notes.add("populator: flag classes are not accessible");
            return null;
        }

        // 3. The populator: the one method with exactly two calls to d().
        for (ClassDef c : lookup.values()) {
            for (Method m : c.getMethods()) {
                MethodImplementation impl = m.getImplementation();
                if (impl == null) continue;
                List<Integer> hits = new ArrayList<>();
                int idx = 0;
                for (Instruction ins : impl.getInstructions()) {
                    if (ins.getOpcode() == Opcode.INVOKE_VIRTUAL
                        && ref((MethodReference) ((ReferenceInstruction) ins).getReference()).equals(ref(p.dRef))) hits.add(idx);
                    idx++;
                }
                if (hits.size() == 2) {
                    if (p.target != null) { notes.add("populator: more than one method calls d() twice"); return null; }
                    p.target = m; p.targetClass = c;
                    p.callIdx = new int[] { hits.get(0), hits.get(1) };
                }
            }
        }
        if (p.target == null) { notes.add("populator: no method calls d() twice"); return null; }

        List<Instruction> insns = new ArrayList<>();
        for (Instruction ins : p.target.getImplementation().getInstructions()) insns.add(ins);
        p.listRead = -1;
        for (int k = p.callIdx[0] + 1; k < insns.size(); k++) {
            Instruction ins = insns.get(k);
            if (ins.getOpcode() == Opcode.INVOKE_VIRTUAL) {
                MethodReference r = (MethodReference) ((ReferenceInstruction) ins).getReference();
                if (r.getParameterTypes().isEmpty() && r.getReturnType().equals("Ljava/lang/Object;") && r.getDefiningClass().equals(p.flagType)) {
                    p.listRead = k; p.valueMethod = r.getName(); break;
                }
            }
        }
        if (p.listRead < 0) { notes.add("populator: group list read not found"); return null; }
        Method valueDef = findMethod(lookup, p.flagType, p.valueMethod, List.of(), "Ljava/lang/Object;");
        if (valueDef == null || !visible(valueDef.getDefiningClass(), valueDef.getAccessFlags())) {
            notes.add("populator: flag value method is not accessible");
            return null;
        }
        for (int k = p.listRead + 1; k < Math.min(insns.size(), p.listRead + 4); k++) {
            Instruction ins = insns.get(k);
            if (ins.getOpcode() == Opcode.CHECK_CAST) { p.listType = ((TypeReference) ((ReferenceInstruction) ins).getReference()).getType(); break; }
        }
        if (p.listType == null) { notes.add("populator: group list type not found"); return null; }
        Method toBytes = findMethod(lookup, p.listType, "toByteArray", List.of(), "[B");
        if (toBytes == null || !visible(toBytes.getDefiningClass(), toBytes.getAccessFlags()) || !classVisible(lookup, p.listType)) {
            notes.add("populator: group list type has no accessible toByteArray()");
            return null;
        }
        return p;
    }

    /** Rewrites the populator when it lives in `dex`. */
    static void patchPopulator(Plan p, DexBackedDexFile dex, Map<String, ClassDef> replaced, List<File> helperSources, File tmp) throws Exception {
        boolean here = false;
        for (ClassDef c : dex.getClasses()) if (c.getType().equals(p.targetClass.getType())) here = true;
        if (!here) return;

        MutableMethodImplementation impl = new MutableMethodImplementation(p.target.getImplementation());
        List<BuilderInstruction> insns = impl.getInstructions();
        for (int k : p.callIdx) {
            if (!(insns.get(k) instanceof BuilderInstruction35c)
                || !ref((MethodReference) ((ReferenceInstruction) insns.get(k)).getReference()).equals(ref(p.dRef))) {
                notes.add("populator: instruction layout of " + p.target.getName() + " is not as expected");
                return;
            }
        }
        if (!(insns.get(p.listRead) instanceof BuilderInstruction35c)) {
            notes.add("populator: instruction layout of " + p.target.getName() + " is not as expected");
            return;
        }
        MethodReference helperFlag = new ImmutableMethodReference(DEFAULTS_HELPER, "flag",
            Arrays.asList(p.declaring, "Ljava/lang/String;", "Ljava/lang/Object;", p.parser), p.flagType);
        MethodReference helperList = new ImmutableMethodReference(DEFAULTS_HELPER, "list", Arrays.asList(p.flagType), "Ljava/lang/Object;");
        for (int k : p.callIdx) {
            BuilderInstruction35c old = (BuilderInstruction35c) insns.get(k);
            impl.replaceInstruction(k, new BuilderInstruction35c(Opcode.INVOKE_STATIC, old.getRegisterCount(),
                old.getRegisterC(), old.getRegisterD(), old.getRegisterE(), old.getRegisterF(), old.getRegisterG(), helperFlag));
        }
        BuilderInstruction35c oldB = (BuilderInstruction35c) insns.get(p.listRead);
        impl.replaceInstruction(p.listRead, new BuilderInstruction35c(Opcode.INVOKE_STATIC, oldB.getRegisterCount(),
            oldB.getRegisterC(), oldB.getRegisterD(), oldB.getRegisterE(), oldB.getRegisterF(), oldB.getRegisterG(), helperList));

        final String tn = p.target.getName();
        final Method tm = p.target;
        List<Method> methods = new ArrayList<>();
        ClassDef base = replaced.getOrDefault(p.targetClass.getType(), p.targetClass);
        for (Method m : base.getMethods()) {
            if (m.getName().equals(tn) && m.getParameterTypes().equals(tm.getParameterTypes()) && m.getReturnType().equals(tm.getReturnType())) {
                methods.add(withImplementation(m, impl));
            } else methods.add(m);
        }
        replaced.put(p.targetClass.getType(), withMethods(base, methods));
        if (helpersAdded.add(DEFAULTS_HELPER)) {
            helperSources.add(write(tmp, "LmorpheMddDefaults.smali", defaultsSmali(p.declaring, p.flagType, p.parser, p.iRef, p.dRef, p.listType,
                p.idToDefault, p.nameField, p.parseMethod, p.valueMethod)));
        }
        report.add("{\"populator\":\"" + p.target.getDefiningClass() + "->" + tn + "\",\"dex\":\"" + currentDex + "\",\"groups\":" + json(p.found)
            + ",\"flagIds\":" + json(new ArrayList<>(p.idToDefault.keySet())) + "}");
    }

    // ---- access checks -------------------------------------------------------------------------

    /**
     * Whether code in the root package (where the helper classes live) may use a member or class
     * that is declared in `owner` with `flags`. Photos is repackaged into the root package, so
     * package-private members there are reachable too.
     */
    static boolean visible(String owner, int flags) {
        if ((flags & AccessFlags.PUBLIC.getValue()) != 0) return true;
        if ((flags & AccessFlags.PRIVATE.getValue()) != 0) return false;
        return owner.indexOf('/') < 0;
    }

    static boolean classVisible(Map<String, ClassDef> lookup, String type) {
        ClassDef c = lookup.get(type);
        return c != null && visible(type, c.getAccessFlags());
    }

    /** Finds a method by name and signature in `type` or one of its superclasses. */
    static Method findMethod(Map<String, ClassDef> lookup, String type, String name, List<String> params, String ret) {
        for (String t = type; t != null; ) {
            ClassDef c = lookup.get(t);
            if (c == null) return null;
            for (Method m : c.getMethods()) {
                if (!m.getName().equals(name) || !m.getReturnType().equals(ret) || m.getParameterTypes().size() != params.size()) continue;
                boolean same = true;
                for (int i = 0; i < params.size(); i++) if (!m.getParameterTypes().get(i).toString().equals(params.get(i))) same = false;
                if (same) return m;
            }
            t = c.getSuperclass();
        }
        return null;
    }

    // ---- helpers -----------------------------------------------------------------------------

    static void deleteTree(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        f.delete();
    }

    /** Reloads a written DEX and decodes every instruction of the changed classes, so a malformed file fails the build. */
    static void verifyOutput(File written, Set<String> expectedTypes) {
        try {
            DexBackedDexFile d = DexFileFactory.loadDexFile(written, Opcodes.getDefault());
            Set<String> present = new HashSet<>();
            for (ClassDef c : d.getClasses()) {
                boolean check = expectedTypes.contains(c.getType());
                if (check) present.add(c.getType());
                for (Method m : c.getMethods()) {
                    MethodImplementation impl = m.getImplementation();
                    if (impl == null || !check) continue;
                    for (Instruction ins : impl.getInstructions()) {
                        if (ins instanceof ReferenceInstruction) ((ReferenceInstruction) ins).getReference().validateReference();
                    }
                }
            }
            if (!present.containsAll(expectedTypes)) throw new IllegalStateException("classes missing from output: " + expectedTypes);
        } catch (Exception e) {
            System.err.println("output " + written.getName() + " failed verification: " + e);
            System.exit(4);
        }
    }


    static Method withImplementation(Method m, MethodImplementation impl) {
        return new ImmutableMethod(m.getDefiningClass(), m.getName(), m.getParameters(), m.getReturnType(),
            m.getAccessFlags(), m.getAnnotations(), m.getHiddenApiRestrictions(), impl);
    }

    static ClassDef withMethods(ClassDef c, List<Method> methods) {
        return new ImmutableClassDef(c.getType(), c.getAccessFlags(), c.getSuperclass(), c.getInterfaces(),
            c.getSourceFile(), c.getAnnotations(), c.getFields(), methods);
    }

    static File write(File dir, String name, String text) throws Exception {
        File f = new File(dir, name);
        Files.writeString(f.toPath(), text, StandardCharsets.UTF_8);
        return f;
    }

    static final String TRUE_SUPPLIER_SMALI =
        ".class public final LmorpheTrueSupplier;\n.super Ljava/lang/Object;\n"
        + ".implements Ljava/util/function/BooleanSupplier;\n\n"
        + ".method public constructor <init>()V\n    .registers 1\n"
        + "    invoke-direct {p0}, Ljava/lang/Object;-><init>()V\n    return-void\n.end method\n\n"
        + ".method public getAsBoolean()Z\n    .registers 2\n    const/4 v0, 0x1\n    return v0\n.end method\n";

    static String defaultsSmali(String cbep, String cber, String parser, MethodReference iRef, MethodReference dRef,
                                String listType, Map<String, String> idToDefault, String nameField,
                                String parseMethod, String valueMethod) {
        StringBuilder s = new StringBuilder();
        s.append(".class public final ").append(DEFAULTS_HELPER).append("\n.super Ljava/lang/Object;\n\n");
        s.append(".method public static flag(").append(cbep).append("Ljava/lang/String;Ljava/lang/Object;").append(parser).append(")").append(cber).append("\n")
         .append("    .registers 6\n")
         .append("    invoke-static {p1}, ").append(DEFAULTS_HELPER).append("->defaultFor(Ljava/lang/String;)Ljava/lang/String;\n")
         .append("    move-result-object v0\n")
         .append("    if-nez v0, :custom\n")
         .append("    invoke-virtual {p0, p1, p2, p3}, ").append(cbep).append("->").append(dRef.getName())
         .append("(Ljava/lang/String;Ljava/lang/Object;").append(parser).append(")").append(cber).append("\n")
         .append("    move-result-object v0\n    return-object v0\n    :custom\n")
         .append("    invoke-virtual {p0, p1, p3, v0}, ").append(cbep).append("->").append(iRef.getName())
         .append("(Ljava/lang/String;").append(parser).append("Ljava/lang/String;)").append(cber).append("\n")
         .append("    move-result-object v0\n    return-object v0\n.end method\n\n");
        s.append(".method public static list(").append(cber).append(")Ljava/lang/Object;\n")
         .append("    .registers 9\n")
         .append("    invoke-virtual {p0}, ").append(cber).append("->").append(valueMethod).append("()Ljava/lang/Object;\n")
         .append("    move-result-object v0\n")
         .append("    iget-object v1, p0, ").append(cber).append("->").append(nameField).append(":Ljava/lang/String;\n")
         .append("    invoke-static {v1}, ").append(DEFAULTS_HELPER).append("->extraFor(Ljava/lang/String;)Ljava/lang/String;\n")
         .append("    move-result-object v1\n")
         .append("    if-eqz v1, :done\n    if-eqz v0, :done\n")
         .append("    check-cast v0, ").append(listType).append("\n")
         .append("    invoke-virtual {v0}, ").append(listType).append("->toByteArray()[B\n")
         .append("    move-result-object v2\n")
         .append("    const/4 v3, 0x3\n")
         .append("    invoke-static {v1, v3}, Landroid/util/Base64;->decode(Ljava/lang/String;I)[B\n")
         .append("    move-result-object v3\n")
         .append("    array-length v4, v2\n    array-length v5, v3\n    add-int v6, v4, v5\n    new-array v6, v6, [B\n")
         .append("    const/4 v7, 0x0\n")
         .append("    invoke-static {v2, v7, v6, v7, v4}, Ljava/lang/System;->arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V\n")
         .append("    invoke-static {v3, v7, v6, v4, v5}, Ljava/lang/System;->arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V\n")
         .append("    const/4 v7, 0x3\n")
         .append("    invoke-static {v6, v7}, Landroid/util/Base64;->encodeToString([BI)Ljava/lang/String;\n")
         .append("    move-result-object v6\n")
         .append("    invoke-virtual {p0, v6}, ").append(cber).append("->").append(parseMethod).append("(Ljava/lang/Object;)Ljava/lang/Object;\n")
         .append("    move-result-object v6\n")
         .append("    if-eqz v6, :done\n    return-object v6\n")
         .append("    :done\n    return-object v0\n.end method\n\n");
        s.append(".method static defaultFor(Ljava/lang/String;)Ljava/lang/String;\n    .registers 3\n");
        int n = 0;
        for (var e : idToDefault.entrySet()) {
            s.append("    const-string v0, \"").append(e.getKey()).append("\"\n")
             .append("    invoke-virtual {p0, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n")
             .append("    move-result v1\n    if-eqz v1, :n").append(n).append("\n")
             .append("    const-string v0, \"").append(e.getValue()).append("\"\n    return-object v0\n    :n").append(n).append("\n");
            n++;
        }
        s.append("    const/4 v0, 0x0\n    return-object v0\n.end method\n\n");
        s.append(".method static extraFor(Ljava/lang/String;)Ljava/lang/String;\n    .registers 3\n")
         .append("    const-string v0, \"3015\"\n")
         .append("    invoke-virtual {p0, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n")
         .append("    move-result v1\n    if-eqz v1, :none\n")
         .append("    const-string v0, \"").append(extraList(idToDefault.keySet())).append("\"\n    return-object v0\n")
         .append("    :none\n    const/4 v0, 0x0\n    return-object v0\n.end method\n");
        return s.toString();
    }

    /** ManifestConfig bytes: repeated field 1 { field 1: flag id }. */
    static String extraList(Iterable<String> ids) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (String id : ids) {
            byte[] raw = id.getBytes(StandardCharsets.US_ASCII);
            b.write(0x0a); b.write(raw.length + 2);
            b.write(0x0a); b.write(raw.length);
            b.write(raw, 0, raw.length);
        }
        return Base64.getEncoder().withoutPadding().encodeToString(b.toByteArray());
    }

    /** The group name is field 1 (a string) of the DataFileGroup defaults. */
    static String groupName(String base64) {
        try {
            byte[] raw = Base64.getDecoder().decode(base64);
            if (raw.length < 3 || raw[0] != 0x0a) return null;
            int len = raw[1] & 0xff;
            if ((raw[1] & 0x80) != 0 || 2 + len > raw.length) return null;
            return new String(raw, 2, len, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String ref(MethodReference r) {
        return r.getDefiningClass() + "->" + r.getName() + r.getParameterTypes() + r.getReturnType();
    }

    static String json(List<String> l) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) sb.append(i > 0 ? "," : "").append('"').append(l.get(i)).append('"');
        return sb.append("]").toString();
    }
}
